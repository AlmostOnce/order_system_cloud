package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.service.AiConcurrencyLimiter;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.RedisOperationsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * AI 模型调用的并发限流实现（用户级 + 全局级）。
 *
 * <p><b>实现方式</b>：用 Redis 有序集合记录每个在途请求，成员为请求唯一标识、分数为
 * 到期时间戳。获取槽位时先用 {@code ZREMRANGEBYSCORE} 清理过期成员，再检查用户与
 * 全局集合的成员数，未超限才同时写入两个集合。相比「计数器 + TTL」，有序集合能做到
 * 逐个槽位过期：实例崩溃没来得及释放时，只有该请求的槽位在到期后消失，不会把整个
 * 计数清零而放行超额并发。</p>
 *
 * <p><b>时钟边界</b>：到期时间取 JVM 当前时间，多实例部署时依赖机器时钟基本同步；
 * 少量时钟偏差只会让槽位提前或延后少量时间失效，不会造成永久占用。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
@Service
public class AiConcurrencyLimiterImpl implements AiConcurrencyLimiter {

    /**
     * 日志对象：记录获取/释放异常，不记录用户输入。
     */
    private static final Logger log = LoggerFactory.getLogger(AiConcurrencyLimiterImpl.class);

    /**
     * 用户级槽位 Key 前缀，后接内部用户编号。
     */
    private static final String USER_KEY_PREFIX = "ai:concurrency:user:";

    /**
     * 全局槽位 Key。
     */
    private static final String GLOBAL_KEY = "ai:concurrency:global";

    /**
     * 获取槽位脚本：清理过期成员 → 用户上限检查 → 全局上限检查 → 同时写入两个集合。
     *
     * <p>KEYS 依次为用户集合、全局集合；ARGV 依次为成员标识、到期时间戳、当前时间戳、
     * 用户上限、全局上限、Key 过期毫秒数。返回 1 成功，-1 用户超限，-2 全局超限；
     * 超限时不写入任何集合，避免只占一半槽位。</p>
     */
    private static final DefaultRedisScript<Long> ACQUIRE_SCRIPT = new DefaultRedisScript<>(
            "redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', ARGV[3]); "
                    + "redis.call('ZREMRANGEBYSCORE', KEYS[2], '-inf', ARGV[3]); "
                    + "if redis.call('ZCARD', KEYS[1]) >= tonumber(ARGV[4]) then return -1 end; "
                    + "if redis.call('ZCARD', KEYS[2]) >= tonumber(ARGV[5]) then return -2 end; "
                    + "redis.call('ZADD', KEYS[1], ARGV[2], ARGV[1]); "
                    + "redis.call('ZADD', KEYS[2], ARGV[2], ARGV[1]); "
                    + "redis.call('PEXPIRE', KEYS[1], ARGV[6]); "
                    + "redis.call('PEXPIRE', KEYS[2], ARGV[6]); "
                    + "return 1;",
            Long.class
    );

    /**
     * 释放槽位脚本：从两个集合移除成员。成员不存在时 ZREM 幂等返回 0。
     */
    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>(
            "redis.call('ZREM', KEYS[1], ARGV[1]); "
                    + "redis.call('ZREM', KEYS[2], ARGV[1]); "
                    + "return 1;",
            Long.class
    );

    /**
     * Redis 基础操作组件。
     */
    private final RedisOperationsService redis;

    /**
     * AI 业务参数配置：读取用户/全局并发上限与槽位存活时长。
     */
    private final AiProperties properties;

    /**
     * 运行指标：记录用户级/全局级限流拒绝次数。
     */
    private final AiMetrics metrics;

    /**
     * 创建并发限流实现。
     *
     * @param redis      Redis 基础操作组件
     * @param properties AI 业务参数配置
     * @param metrics    运行指标
     */
    public AiConcurrencyLimiterImpl(RedisOperationsService redis, AiProperties properties, AiMetrics metrics) {
        this.redis = redis;
        this.properties = properties;
        this.metrics = metrics;
    }

    /**
     * 尝试获取一个在途槽位，可指定场景级用户并发上限。
     *
     * <p>用户级与全局级同时占用；任一级超限立即失败，不等待、不排队。</p>
     *
     * @param userId             内部用户编号
     * @param userMaxConcurrency 场景级用户并发上限覆盖值；为空或非正数时沿用全局配置
     * @return 槽位句柄
     * @throws BusinessException 用户或全局并发超限（429），或 Redis 不可用（503）时抛出
     */
    @Override
    public Slot acquire(long userId, Integer userMaxConcurrency) {
        long slotTtlMillis = Duration.ofSeconds(
                properties.getQuota().getConcurrencySlotTtlSeconds()).toMillis();
        long now = System.currentTimeMillis();
        String member = UUID.randomUUID().toString();
        int userLimit = userMaxConcurrency != null && userMaxConcurrency > 0
                ? userMaxConcurrency : properties.getQuota().getUserMaxConcurrency();
        try {
            Long result = redis.executeScript(
                    ACQUIRE_SCRIPT,
                    List.of(userKey(userId), GLOBAL_KEY),
                    member,
                    String.valueOf(now + slotTtlMillis),
                    String.valueOf(now),
                    String.valueOf(userLimit),
                    String.valueOf(properties.getQuota().getGlobalMaxConcurrency()),
                    String.valueOf(slotTtlMillis)
            );
            if (result == null) {
                // 无返回说明连接或序列化异常，无法确认并发上限，按失败关闭处理。
                throw new BusinessException(AiErrorCode.QUOTA_UNAVAILABLE);
            }
            if (result == -1L) {
                metrics.concurrencyRejected("user");
                throw new BusinessException(AiErrorCode.CONCURRENCY_LIMITED);
            }
            if (result == -2L) {
                metrics.concurrencyRejected("global");
                throw new BusinessException(AiErrorCode.CONCURRENCY_LIMITED);
            }
            if (result != 1L) {
                // 未知返回码说明脚本与实现不一致，不能当作已获得槽位。
                log.error("AI 并发槽位脚本返回未知结果：{}", result);
                throw new BusinessException(AiErrorCode.QUOTA_UNAVAILABLE);
            }
            return new SlotHandle(userId, member);
        } catch (BusinessException exception) {
            // 限流拒绝是预期业务结果，不能被当成 Redis 故障再包一层。
            throw exception;
        } catch (RuntimeException exception) {
            log.error("获取 AI 并发槽位失败，已拒绝本次模型调用，user={}", userId, exception);
            metrics.concurrencyRejected("unavailable");
            throw new BusinessException(AiErrorCode.QUOTA_UNAVAILABLE);
        }
    }

    /**
     * 从 Redis 移除指定槽位。
     *
     * @param userId 内部用户编号
     * @param member 槽位成员标识
     */
    private void releaseSlot(long userId, String member) {
        try {
            redis.executeScript(RELEASE_SCRIPT, List.of(userKey(userId), GLOBAL_KEY), member);
        } catch (RuntimeException exception) {
            // 释放失败不影响已经完成的回答；槽位会在到期时间后自动清理。
            log.warn("释放 AI 并发槽位失败，槽位将在过期后自动回收，user={}", userId, exception);
        }
    }

    /**
     * 生成用户级槽位 Key。
     *
     * @param userId 内部用户编号
     * @return Redis Key
     */
    private static String userKey(long userId) {
        return USER_KEY_PREFIX + userId;
    }

    /**
     * 槽位句柄实现。
     *
     * <p>持有用户与成员标识，关闭时委托限流器从两个集合删除；用原子布尔保证 close
     * 幂等，重复关闭不会产生多余的 Redis 调用。</p>
     */
    private final class SlotHandle implements Slot {

        /**
         * 槽位所属用户，释放时用于定位用户级集合。
         */
        private final long userId;

        /**
         * 槽位成员标识，释放时用于定位有序集合中的成员。
         */
        private final String member;

        /**
         * 是否已释放，保证 close 幂等。
         */
        private final AtomicBoolean released = new AtomicBoolean(false);

        /**
         * 创建槽位句柄。
         *
         * @param userId 内部用户编号
         * @param member 槽位成员标识
         */
        private SlotHandle(long userId, String member) {
            this.userId = userId;
            this.member = member;
        }

        /**
         * 释放槽位；重复调用安全。
         */
        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                releaseSlot(userId, member);
            }
        }
    }
}
