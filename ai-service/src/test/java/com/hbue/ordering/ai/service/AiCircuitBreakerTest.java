package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.service.impl.AiCircuitBreakerImpl;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.common.redis.RedisOperationsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 熔断器单元测试。
 *
 * <p>覆盖 P0-3 的状态映射与失败语义：脚本返回 1/2/0 分别对应放行、半开探测与拒绝；
 * 状态存储不可用时按放行处理，不把一次 Redis 抖动放大成 AI 全不可用；失败脚本返回
 * 打开标记时登记熔断指标。测试使用 Redis 操作桩，不连接真实 Redis，Lua 脚本本身
 * 需要运行期验证。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
class AiCircuitBreakerTest {

    /**
     * Redis 操作桩。
     */
    private RedisOperationsService redis;

    /**
     * 指标桩。
     */
    private AiMetrics metrics;

    /**
     * 被测熔断器。
     */
    private AiCircuitBreaker circuitBreaker;

    /**
     * 测试配置：默认参数即生产默认值。
     */
    private AiProperties properties;

    /**
     * 初始化测试依赖。
     */
    @BeforeEach
    void setUp() {
        redis = mock(RedisOperationsService.class);
        metrics = mock(AiMetrics.class);
        properties = new AiProperties();
        circuitBreaker = new AiCircuitBreakerImpl(redis, properties, metrics);
    }

    /**
     * 校验脚本返回 1 时正常放行。
     */
    @Test
    void shouldAllowWhenScriptReturnsNormal() {
        stubScriptResult(1L);

        assertEquals(AiCircuitBreaker.Decision.NORMAL, circuitBreaker.allow("ollama"));
    }

    /**
     * 校验脚本返回 2 时作为半开探测放行。
     */
    @Test
    void shouldReturnProbeWhenScriptReturnsProbe() {
        stubScriptResult(2L);

        assertEquals(AiCircuitBreaker.Decision.PROBE, circuitBreaker.allow("ollama"));
    }

    /**
     * 校验脚本返回 0 时拒绝调用。
     */
    @Test
    void shouldDenyWhenScriptReturnsDeny() {
        stubScriptResult(0L);

        assertEquals(AiCircuitBreaker.Decision.DENY, circuitBreaker.allow("ollama"));
    }

    /**
     * 校验状态存储异常时按放行处理，并登记存储失败指标。
     */
    @Test
    void shouldFailOpenWhenRedisUnavailable() {
        when(redis.executeScript(any(), anyList(), any(Object[].class)))
                .thenThrow(new IllegalStateException("redis down"));

        assertEquals(AiCircuitBreaker.Decision.NORMAL, circuitBreaker.allow("ollama"));
        verify(metrics).circuitStorageFailure("ollama");
    }

    /**
     * 校验失败脚本返回打开标记时登记熔断打开指标。
     */
    @Test
    void shouldRecordCircuitOpenedMetric() {
        stubScriptResult(1L);

        circuitBreaker.recordFailure("ollama", true);

        verify(metrics).circuitOpened("ollama");
    }

    /**
     * 校验关闭重试与熔断后不再访问 Redis，行为退化为直接放行。
     */
    @Test
    void shouldBypassWhenResilienceDisabled() {
        properties.getResilience().setEnabled(false);

        assertEquals(AiCircuitBreaker.Decision.NORMAL, circuitBreaker.allow("ollama"));
        verifyNoInteractions(redis);
    }

    /**
     * 统一桩：任意脚本调用都返回指定结果。
     *
     * @param result 脚本返回值
     */
    private void stubScriptResult(Long result) {
        when(redis.executeScript(any(), anyList(), any(Object[].class))).thenReturn(result);
    }
}
