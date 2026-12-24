package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.service.AiQuotaService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.RedisOperationsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * token 配额实现单元测试。
 *
 * <p>固定 P1-1 的配额分支：预留成功、场景/用户/全局三级超限、Redis 不可用时失败
 * 关闭，以及校正与释放的差额方向。测试用 Redis 脚本桩返回码模拟 Lua 结果，不连接
 * 真实 Redis；Lua 脚本本身的原子性仍需运行期验证。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
class AiQuotaServiceImplTest {

    /**
     * Redis 操作桩。
     */
    private RedisOperationsService redis;

    /**
     * 指标桩。
     */
    private AiMetrics metrics;

    /**
     * 被测配额服务。
     */
    private AiQuotaServiceImpl quotaService;

    /**
     * 测试配置。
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
        quotaService = new AiQuotaServiceImpl(redis, properties, metrics);
    }

    /**
     * 校验脚本返回 1 时预留成功，凭据字段来自当前配置。
     */
    @Test
    void shouldReserveWhenScriptReturnsSuccess() {
        stubScriptResult(1L);

        AiQuotaService.QuotaReservation reservation =
                quotaService.reserve(7L, "assistant");

        assertNotNull(reservation);
        assertEquals(7L, reservation.userId());
        assertEquals("assistant", reservation.sceneCode());
        assertEquals(LocalDate.now(), reservation.date());
        assertEquals(properties.getQuota().getReservationTokens(), reservation.reservedTokens());
    }

    /**
     * 校验场景额度不足时返回场景专用错误码并登记拒绝维度。
     */
    @Test
    void shouldRejectWhenSceneQuotaExceeded() {
        stubScriptResult(-1L);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> quotaService.reserve(7L, "assistant"));

        assertEquals(AiErrorCode.SCENE_QUOTA_EXCEEDED.code(), exception.getErrorCode().code());
        verify(metrics).quotaRejected("scene");
    }

    /**
     * 校验用户总量不足时返回用户错误码。
     */
    @Test
    void shouldRejectWhenUserQuotaExceeded() {
        stubScriptResult(-2L);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> quotaService.reserve(7L, "assistant"));

        assertEquals(AiErrorCode.USER_QUOTA_EXCEEDED.code(), exception.getErrorCode().code());
        verify(metrics).quotaRejected("user");
    }

    /**
     * 校验全平台预算不足时返回全局错误码。
     */
    @Test
    void shouldRejectWhenGlobalQuotaExceeded() {
        stubScriptResult(-3L);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> quotaService.reserve(7L, "assistant"));

        assertEquals(AiErrorCode.GLOBAL_QUOTA_EXCEEDED.code(), exception.getErrorCode().code());
        verify(metrics).quotaRejected("global");
    }

    /**
     * 校验 Redis 异常时失败关闭，不放行无法确认成本的模型调用。
     */
    @Test
    void shouldFailClosedWhenRedisUnavailable() {
        when(redis.executeScript(any(), anyList(), any(Object[].class)))
                .thenThrow(new IllegalStateException("redis down"));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> quotaService.reserve(7L, "assistant"));

        assertEquals(AiErrorCode.QUOTA_UNAVAILABLE.code(), exception.getErrorCode().code());
        verify(metrics).quotaRejected("unavailable");
    }

    /**
     * 校验结算按「实际用量 - 预留」调整，而不是重复累加实际用量。
     */
    @Test
    void shouldSettleByDelta() {
        stubScriptResult(1L);
        AiQuotaService.QuotaReservation reservation = quotaService.reserve(7L, "assistant");

        quotaService.settle(reservation, 500L);

        // 预留 800、实际 500，差额为 -300。
        verify(redis).executeScript(any(), anyList(), eq("-300"));
    }

    /**
     * 校验失败释放退回全部预留。
     */
    @Test
    void shouldReleaseFullReservation() {
        stubScriptResult(1L);
        AiQuotaService.QuotaReservation reservation = quotaService.reserve(7L, "assistant");

        quotaService.release(reservation);

        verify(redis).executeScript(any(), anyList(), eq("-800"));
    }

    /**
     * 校验场景级每日上限覆盖值传入 Lua 脚本的场景额度参数，为空时沿用全局默认。
     */
    @Test
    void shouldPassSceneDailyLimitOverrideToScript() {
        stubScriptResult(1L);

        quotaService.reserve(7L, "assistant", 9000L);

        verify(redis).executeScript(any(), anyList(),
                eq("800"), eq("9000"), eq("20000"), eq("5000000"), anyString());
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
