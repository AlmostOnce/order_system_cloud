package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.service.AiCircuitBreaker;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.common.redis.RedisOperationsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;

/**
 * 按模型提供方维度计数的熔断实现。
 *
 * <p>三个 Lua 脚本分别完成「原子判断是否放行」「累计失败并在阈值处打开」「成功清零」，
 * 判断与写入之间没有可被其它实例插入的中间状态。状态 Hash 的 TTL 取冷却时长的 5 倍
 * 与 10 分钟中的较大值：既能覆盖连续失败的累计窗口，又不会让长期无请求的提供方永远
 * 停留在旧状态。</p>
 *
 * <p>失败与成功记录只做尽力写入；写失败只告警，不改变调用结果。状态存储不可用时的
 * 放行语义见 {@link AiCircuitBreaker} 的接口说明。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
@Service
public class AiCircuitBreakerImpl implements AiCircuitBreaker {

    /**
     * 日志对象：只记录提供方、冷却时长与异常类型，不记录模型输入输出。
     */
    private static final Logger log = LoggerFactory.getLogger(AiCircuitBreakerImpl.class);

    /**
     * 熔断状态 Key 前缀，后接提供方标识。
     */
    private static final String KEY_PREFIX = "ai:circuit:";

    /**
     * 放行判断脚本。
     *
     * <p>KEYS[1] 为状态 Hash；ARGV 依次为当前毫秒时间戳、探测租约到期时间戳、状态
     * Key 的 TTL 毫秒数。返回 1 表示正常放行，2 表示作为半开探测放行，0 表示拒绝。
     * 冷却已过（openUntil 大于 0 且不大于当前时间）时，用 probeUntil 做原子抢占，
     * 保证同一时刻只有一个探测请求。</p>
     */
    private static final DefaultRedisScript<Long> ALLOW_SCRIPT = new DefaultRedisScript<>(
            "local openUntil = tonumber(redis.call('HGET', KEYS[1], 'openUntil') or '0'); "
                    + "local probeUntil = tonumber(redis.call('HGET', KEYS[1], 'probeUntil') or '0'); "
                    + "local now = tonumber(ARGV[1]); "
                    + "if openUntil > now then return 0 end; "
                    + "if openUntil > 0 then "
                    + "if probeUntil > now then return 0 end; "
                    + "redis.call('HSET', KEYS[1], 'probeUntil', ARGV[2]); "
                    + "redis.call('PEXPIRE', KEYS[1], ARGV[3]); "
                    + "return 2; "
                    + "end; "
                    + "return 1;",
            Long.class
    );

    /**
     * 失败累计脚本。
     *
     * <p>KEYS[1] 为状态 Hash；ARGV 依次为失败阈值、当前时间戳、冷却毫秒数、是否为
     * 半开探测（1/0）、状态 Key 的 TTL 毫秒数。返回 1 表示本次失败触发了熔断打开，
     * 0 表示只是累计。探测失败立即打开，不依赖阈值。</p>
     */
    private static final DefaultRedisScript<Long> FAILURE_SCRIPT = new DefaultRedisScript<>(
            "local failures = redis.call('HINCRBY', KEYS[1], 'failures', 1); "
                    + "redis.call('HSET', KEYS[1], 'probeUntil', 0); "
                    + "local isProbe = tonumber(ARGV[4]); "
                    + "if isProbe == 1 or failures >= tonumber(ARGV[1]) then "
                    + "redis.call('HSET', KEYS[1], 'openUntil', tonumber(ARGV[2]) + tonumber(ARGV[3])); "
                    + "redis.call('HSET', KEYS[1], 'failures', 0); "
                    + "redis.call('PEXPIRE', KEYS[1], ARGV[5]); "
                    + "return 1; "
                    + "end; "
                    + "redis.call('PEXPIRE', KEYS[1], ARGV[5]); "
                    + "return 0;",
            Long.class
    );

    /**
     * 成功清零脚本：删除整个状态 Hash，连续失败与探测租约一并复位。
     */
    private static final DefaultRedisScript<Long> SUCCESS_SCRIPT = new DefaultRedisScript<>(
            "redis.call('DEL', KEYS[1]); return 1;",
            Long.class
    );

    /**
     * Redis 基础操作组件。
     */
    private final RedisOperationsService redis;

    /**
     * AI 业务参数配置，读取重试与熔断参数。
     */
    private final AiProperties properties;

    /**
     * 运行指标：记录熔断打开、跳过与状态存储不可用次数。
     */
    private final AiMetrics metrics;

    /**
     * 创建熔断实现。
     *
     * @param redis      Redis 基础操作组件
     * @param properties AI 业务参数配置
     * @param metrics    运行指标
     */
    public AiCircuitBreakerImpl(RedisOperationsService redis, AiProperties properties, AiMetrics metrics) {
        this.redis = redis;
        this.properties = properties;
        this.metrics = metrics;
    }

    /**
     * 判断当前请求是否允许调用指定提供方。
     *
     * @param provider 提供方标识，来自配置而非请求参数
     * @return 放行决策；状态存储不可用时按放行处理
     */
    @Override
    public Decision allow(String provider) {
        if (!properties.getResilience().isEnabled()) {
            return Decision.NORMAL;
        }
        long now = System.currentTimeMillis();
        long probeTtlMillis = Duration.ofSeconds(
                properties.getResilience().getHalfOpenProbeTtlSeconds()).toMillis();
        try {
            Long result = redis.executeScript(
                    ALLOW_SCRIPT,
                    List.of(key(provider)),
                    String.valueOf(now),
                    String.valueOf(now + probeTtlMillis),
                    String.valueOf(stateTtlMillis())
            );
            if (result == null) {
                return failOpen(provider, "读取", null);
            }
            if (result == 2L) {
                return Decision.PROBE;
            }
            if (result == 1L) {
                return Decision.NORMAL;
            }
            if (result == 0L) {
                return Decision.DENY;
            }
            // 未知返回码说明脚本与实现不一致，不能据此阻断调用，按放行并留告警。
            return failOpen(provider, "读取", null);
        } catch (RuntimeException exception) {
            return failOpen(provider, "读取", exception);
        }
    }

    /**
     * 记录一次调用成功：清零连续失败并关闭熔断。
     *
     * @param provider 提供方标识
     */
    @Override
    public void recordSuccess(String provider) {
        if (!properties.getResilience().isEnabled()) {
            return;
        }
        try {
            redis.executeScript(SUCCESS_SCRIPT, List.of(key(provider)));
        } catch (RuntimeException exception) {
            log.warn("清理 AI 熔断状态失败，provider={}，exceptionType={}",
                    provider, exception.getClass().getSimpleName());
        }
    }

    /**
     * 记录一次调用失败，达到阈值或探测失败时打开熔断。
     *
     * @param provider 提供方标识
     * @param probe    本次调用是否为半开探测
     */
    @Override
    public void recordFailure(String provider, boolean probe) {
        if (!properties.getResilience().isEnabled()) {
            return;
        }
        AiProperties.Resilience config = properties.getResilience();
        try {
            Long result = redis.executeScript(
                    FAILURE_SCRIPT,
                    List.of(key(provider)),
                    String.valueOf(config.getFailureThreshold()),
                    String.valueOf(System.currentTimeMillis()),
                    String.valueOf(config.getOpenCooldownMs()),
                    probe ? "1" : "0",
                    String.valueOf(stateTtlMillis())
            );
            if (result != null && result == 1L) {
                metrics.circuitOpened(provider);
                log.warn("AI 提供方熔断打开，provider={}，cooldownMs={}，reason={}",
                        provider, config.getOpenCooldownMs(), probe ? "半开探测失败" : "连续失败达到阈值");
            }
        } catch (RuntimeException exception) {
            log.warn("记录 AI 熔断失败计数失败，provider={}，exceptionType={}",
                    provider, exception.getClass().getSimpleName());
        }
    }

    /**
     * 熔断状态存储不可用时的统一处理：记录指标与告警后放行。
     *
     * @param provider  提供方标识
     * @param action    失败动作，用于日志区分
     * @param exception 原始异常，可为空
     * @return 固定返回放行
     */
    private Decision failOpen(String provider, String action, RuntimeException exception) {
        metrics.circuitStorageFailure(provider);
        log.warn("AI 熔断状态{}失败，按放行处理，provider={}，exceptionType={}",
                action, provider, exception == null ? "unknown" : exception.getClass().getSimpleName());
        return Decision.NORMAL;
    }

    /**
     * 生成提供方对应的状态 Key。
     *
     * <p>提供方标识来自配置，不接受请求参数覆盖；空值统一写成 unknown，避免产生
     * 形如 {@code ai:circuit:} 的共享 Key 把不同提供方混在一起。</p>
     *
     * @param provider 提供方标识
     * @return Redis Key
     */
    private static String key(String provider) {
        String normalized = provider == null || provider.isBlank() ? "unknown" : provider.trim();
        return KEY_PREFIX + normalized;
    }

    /**
     * 计算状态 Key 的存活时长。
     *
     * @return TTL 毫秒数
     */
    private long stateTtlMillis() {
        long cooldown = properties.getResilience().getOpenCooldownMs();
        return Math.max(cooldown * 5L, Duration.ofMinutes(10).toMillis());
    }
}
