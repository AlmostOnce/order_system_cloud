package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.RedisOperationsService;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 导出频次限制器的单元测试。
 *
 * <p>覆盖窗口内放行、超过上限返回 429、Redis 结果无法确认或异常时放行、操作者身份缺失返回 400；
 * 不启动 Spring 容器、不连接 Redis。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
class AdminReportExportGuardTest {

    /**
     * 构造限制器：窗口 600 秒、最多 10 次。
     *
     * @param redis Redis 替身
     * @return 限制器
     */
    private static AdminReportExportGuard guard(RedisOperationsService redis) {
        return new AdminReportExportGuard(redis, true, 10, 600);
    }

    /**
     * 计数未超过上限时放行，并按操作者维度使用固定窗口计数。
     */
    @Test
    void allowsWithinLimit() {
        RedisOperationsService redis = mock(RedisOperationsService.class);
        when(redis.increment(eq("statistics:report:export:rate:7"), any(Duration.class))).thenReturn(10L);

        assertDoesNotThrow(() -> guard(redis).check(7L));

        verify(redis).increment("statistics:report:export:rate:7", Duration.ofSeconds(600));
    }

    /**
     * 计数超过上限时抛出 429 业务异常。
     */
    @Test
    void rejectsWhenLimitExceeded() {
        RedisOperationsService redis = mock(RedisOperationsService.class);
        when(redis.increment(anyString(), any(Duration.class))).thenReturn(11L);

        BusinessException exception = assertThrows(BusinessException.class, () -> guard(redis).check(7L));
        assertEquals(CommonErrorCode.TOO_MANY_REQUESTS, exception.getErrorCode());
    }

    /**
     * Redis 计数结果无法确认时放行，避免基础设施故障阻断导出。
     */
    @Test
    void allowsWhenRedisReturnsNull() {
        RedisOperationsService redis = mock(RedisOperationsService.class);
        when(redis.increment(anyString(), any(Duration.class))).thenReturn(null);

        assertDoesNotThrow(() -> guard(redis).check(7L));
    }

    /**
     * Redis 异常时放行并记录告警，不向上抛出。
     */
    @Test
    void allowsWhenRedisThrows() {
        RedisOperationsService redis = mock(RedisOperationsService.class);
        when(redis.increment(anyString(), any(Duration.class))).thenThrow(new IllegalStateException("redis down"));

        assertDoesNotThrow(() -> guard(redis).check(7L));
    }

    /**
     * 操作者身份缺失时拒绝，不把缺失身份当成匿名共享配额。
     */
    @Test
    void rejectsMissingOperator() {
        RedisOperationsService redis = mock(RedisOperationsService.class);

        BusinessException exception = assertThrows(BusinessException.class, () -> guard(redis).check(null));
        assertEquals(CommonErrorCode.BAD_REQUEST, exception.getErrorCode());
    }
}
