package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.common.redis.RedisOperationsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

/**
 * 管理端报表短时缓存。
 *
 * <p>缓存对象是报表服务聚合后的响应 VO，按「命名空间 + 数据范围指纹 + 区间/粒度/对比/条数等参数」
 * 生成稳定键，并以 Redis 中的全局版本号做命名空间隔离：任何写事件（支付销量投影、退款投影）
 * 或预聚合任务物化/重建/修复后递增版本号，旧版本键自然不再命中，等待短 TTL 过期回收。
 * 这样无需按前缀扫描删除，也不会出现「删除到一半」的中间态。</p>
 *
 * <p>失效时机：投影服务在本地事务提交后通过 {@link #invalidateAfterCommit()} 递增版本，
 * 避免事务尚未提交时新版本键就被写入旧数据；定时任务物化完成后直接调用 {@link #invalidate()}。
 * 版本号递增失败只记录告警，不阻断业务——缓存条目本身带短 TTL，最坏情况是脏数据多存活一个 TTL。</p>
 *
 * <p>降级策略：缓存是纯加速层，任何 Redis 或序列化异常都按「未命中」处理并回退数据库聚合，
 * 绝不因缓存故障让报表接口失败，也不把反序列化失败当作业务数据返回。反序列化异常按
 * 缓存未命中处理，保证模型演进时旧缓存自然失效。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Component
public class AdminReportCacheService {

    /**
     * 当前类日志对象。
     */
    private static final Logger log = LoggerFactory.getLogger(AdminReportCacheService.class);

    /**
     * 缓存键前缀，与其他统计 Redis 键空间隔离。
     */
    static final String KEY_PREFIX = "statistics:report:cache:";

    /**
     * 缓存版本号 Key，递增后所有旧版本缓存键不再被读取。
     */
    static final String VERSION_KEY = "statistics:report:cache:version";

    /**
     * 统一 Redis 操作封装，业务代码不直接持有 RedisTemplate。
     */
    private final RedisOperationsService redis;

    /**
     * JSON 编解码器，由 Spring Boot 自动配置注入，支持 java.time 与 record。
     */
    private final ObjectMapper json;

    /**
     * 缓存开关；关闭后所有缓存读写都直接跳过，报表回退实时聚合。
     */
    private final boolean enabled;

    /**
     * 缓存有效期（秒）；小于等于 0 视为关闭缓存。
     */
    private final long ttlSeconds;

    /**
     * 创建报表缓存服务。
     *
     * @param redis      Redis 操作封装
     * @param json       JSON 编解码器
     * @param enabled    缓存开关，默认 true
     * @param ttlSeconds 缓存有效期（秒），默认 60
     */
    public AdminReportCacheService(RedisOperationsService redis,
                                   ObjectMapper json,
                                   @Value("${statistics.report.cache.enabled:true}") boolean enabled,
                                   @Value("${statistics.report.cache-ttl-seconds:60}") long ttlSeconds) {
        this.redis = redis;
        this.json = json;
        this.enabled = enabled;
        this.ttlSeconds = ttlSeconds;
    }

    /**
     * 生成带当前版本号的缓存键。
     *
     * <p>参数拼接后做 SHA-256 摘要，避免窗口列表很长时 Redis 键过长；版本读取失败或缓存关闭时
     * 返回 null，调用方据此跳过缓存直接回源。</p>
     *
     * @param namespace   业务命名空间，例如 sales-report、overview、product-ranking
     * @param fingerprint 数据范围指纹，由 {@code AdminReportSupport#scopeFingerprint} 生成
     * @param parts       影响结果的其他请求参数，按固定顺序传入
     * @return 缓存键；不可缓存时为 null
     */
    public String key(String namespace, String fingerprint, Object... parts) {
        if (!enabled || ttlSeconds <= 0 || namespace == null || namespace.isBlank()) {
            return null;
        }
        String version;
        try {
            String current = redis.getValue(VERSION_KEY);
            version = current == null || current.isBlank() ? "0" : current;
        } catch (RuntimeException exception) {
            // Redis 不可用时跳过缓存：报表仍可回源数据库，不因缓存故障拒绝服务。
            log.warn("报表缓存版本读取失败，本次跳过缓存 namespace={}", namespace, exception);
            return null;
        }
        StringBuilder canonical = new StringBuilder(namespace).append('|').append(fingerprint == null ? "" : fingerprint);
        if (parts != null) {
            for (Object part : parts) {
                canonical.append('|').append(part == null ? "" : part);
            }
        }
        return KEY_PREFIX + version + ":" + namespace + ":" + sha256(canonical.toString());
    }

    /**
     * 读取缓存并反序列化为目标类型。
     *
     * @param key  缓存键；为 null 时直接返回 null
     * @param type 目标类型
     * @param <T>  目标类型泛型
     * @return 反序列化结果；未命中、键为空或读取失败时返回 null
     */
    public <T> T get(String key, Class<T> type) {
        if (key == null || type == null) {
            return null;
        }
        try {
            String raw = redis.getValue(key);
            if (raw == null || raw.isBlank()) {
                return null;
            }
            return json.readValue(raw, type);
        } catch (Exception exception) {
            // 反序列化失败同样按未命中处理：旧格式缓存自然失效，不让缓存格式阻断报表。
            log.warn("报表缓存读取或反序列化失败，按未命中回源 key={}", key, exception);
            return null;
        }
    }

    /**
     * 写入缓存；序列化或 Redis 失败只记录告警，不影响调用方返回结果。
     *
     * @param key   缓存键；为 null 时跳过
     * @param value 待缓存对象
     */
    public void put(String key, Object value) {
        if (key == null || value == null) {
            return;
        }
        try {
            redis.setValue(key, json.writeValueAsString(value), Duration.ofSeconds(ttlSeconds));
        } catch (Exception exception) {
            log.warn("报表缓存写入失败，本次仅返回实时聚合结果 key={}", key, exception);
        }
    }

    /**
     * 立即递增缓存版本，使所有已缓存报表响应失效。
     *
     * <p>用于定时物化/重建/修复任务完成后；失败只记录告警，依赖短 TTL 兜底。</p>
     */
    public void invalidate() {
        if (!enabled) {
            return;
        }
        try {
            redis.increment(VERSION_KEY);
        } catch (RuntimeException exception) {
            log.warn("报表缓存版本递增失败，旧缓存将在 TTL 到期后自然失效", exception);
        }
    }

    /**
     * 在当前事务提交后递增缓存版本；没有活动事务同步时立即递增。
     *
     * <p>投影服务在本地事务内写入事实表，若提交前就递增版本，并发读请求可能把未提交前的旧数据
     * 写入新版本键，导致提交后仍命中旧结果直到 TTL 过期；注册 afterCommit 可避免这一竞态。
     * 事务回滚时不会触发 afterCommit，缓存保持原状，与数据未变化的事实一致。</p>
     */
    public void invalidateAfterCommit() {
        if (!enabled) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    invalidate();
                }
            });
            return;
        }
        invalidate();
    }

    /**
     * 计算字符串的 SHA-256 十六进制摘要。
     *
     * @param text 原文
     * @return 64 位十六进制摘要
     */
    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            // 标准 JDK 必带 SHA-256，缺失属于运行环境异常，直接抛出而不是静默降级。
            throw new IllegalStateException("当前运行环境不支持 SHA-256", exception);
        }
    }
}
