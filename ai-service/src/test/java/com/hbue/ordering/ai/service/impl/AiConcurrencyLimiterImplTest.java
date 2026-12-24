package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.service.AiConcurrencyLimiter;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.RedisOperationsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 并发限流实现单元测试。
 *
 * <p>固定 P1-1 的并发分支：用户级/全局级超限、Redis 不可用时失败关闭，以及槽位
 * 关闭幂等。测试用 Redis 脚本桩返回码模拟 Lua 结果，不连接真实 Redis。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
class AiConcurrencyLimiterImplTest {

    /**
     * Redis 操作桩。
     */
    private RedisOperationsService redis;

    /**
     * 指标桩。
     */
    private AiMetrics metrics;

    /**
     * 被测限流器。
     */
    private AiConcurrencyLimiterImpl limiter;

    /**
     * 初始化测试依赖。
     */
    @BeforeEach
    void setUp() {
        redis = mock(RedisOperationsService.class);
        metrics = mock(AiMetrics.class);
        limiter = new AiConcurrencyLimiterImpl(redis, new AiProperties(), metrics);
    }

    /**
     * 校验脚本返回 1 时获得槽位，关闭后释放一次。
     */
    @Test
    void shouldAcquireAndReleaseSlotOnce() {
        when(redis.executeScript(any(), anyList(), any(Object[].class))).thenReturn(1L);

        AiConcurrencyLimiter.Slot slot = limiter.acquire(7L);
        assertNotNull(slot);

        // 清空获取槽位的调用记录，再验证关闭幂等只产生一次释放。
        reset(redis);
        slot.close();
        slot.close();

        verify(redis, times(1)).executeScript(any(), anyList(), any(Object[].class));
    }

    /**
     * 校验用户级并发超限返回 429，并登记用户维度。
     */
    @Test
    void shouldRejectWhenUserConcurrencyExceeded() {
        when(redis.executeScript(any(), anyList(), any(Object[].class))).thenReturn(-1L);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> limiter.acquire(7L));

        assertEquals(AiErrorCode.CONCURRENCY_LIMITED.code(), exception.getErrorCode().code());
        verify(metrics).concurrencyRejected("user");
    }

    /**
     * 校验全局并发超限返回 429，并登记全局维度。
     */
    @Test
    void shouldRejectWhenGlobalConcurrencyExceeded() {
        when(redis.executeScript(any(), anyList(), any(Object[].class))).thenReturn(-2L);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> limiter.acquire(7L));

        assertEquals(AiErrorCode.CONCURRENCY_LIMITED.code(), exception.getErrorCode().code());
        verify(metrics).concurrencyRejected("global");
    }

    /**
     * 校验场景级并发上限覆盖值传入 Lua 脚本的用户上限参数，全局上限仍取全局配置。
     */
    @Test
    void shouldPassUserConcurrencyOverrideToScript() {
        when(redis.executeScript(any(), anyList(), any(Object[].class))).thenReturn(1L);

        limiter.acquire(7L, 2);

        verify(redis).executeScript(any(), anyList(),
                anyString(), anyString(), anyString(), eq("2"), eq("4"), anyString());
    }

    /**
     * 校验 Redis 异常时失败关闭，返回额度校验不可用而不是放行。
     */
    @Test
    void shouldFailClosedWhenRedisUnavailable() {
        when(redis.executeScript(any(), anyList(), any(Object[].class)))
                .thenThrow(new IllegalStateException("redis down"));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> limiter.acquire(7L));

        assertEquals(AiErrorCode.QUOTA_UNAVAILABLE.code(), exception.getErrorCode().code());
        verify(metrics).concurrencyRejected("unavailable");
    }
}
