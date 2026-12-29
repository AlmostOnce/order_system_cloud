package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.product.api.client.WindowInternalClient;
import com.hbue.ordering.statistics.service.StatisticsPreAggregationService;
import com.hbue.ordering.statistics.service.StatisticsScopeResolver;
import com.hbue.ordering.statistics.service.impl.AdminReportSupport.ResolvedScope;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 管理端报表区间上限分级与范围指纹的单元测试。
 *
 * <p>覆盖预聚合已覆盖时放宽上限、未覆盖时保持严格上限、HOUR 粒度独立上限与固定端点上限，
 * 以及范围指纹对窗口顺序不敏感的稳定性；不启动 Spring 容器、不连接数据库。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
class AdminReportSupportRangeTest {

    /**
     * 构造被测支撑组件。
     *
     * @param covered 预聚合是否覆盖请求区间
     * @return 支撑组件
     */
    private static AdminReportSupport support(boolean covered) {
        StatisticsScopeResolver resolver = mock(StatisticsScopeResolver.class);
        WindowInternalClient windows = mock(WindowInternalClient.class);
        StatisticsPreAggregationService aggregation = mock(StatisticsPreAggregationService.class);
        when(aggregation.isCovered(any(), any())).thenReturn(covered);
        return new AdminReportSupport(resolver, windows, aggregation, "token");
    }

    /**
     * 未覆盖时 DAY 粒度仍限制 92 天，覆盖后放宽到 366 天。
     */
    @Test
    void relaxedDayRangeOnlyWhenCovered() {
        LocalDateTime from = LocalDateTime.of(2026, 1, 1, 0, 0);
        LocalDateTime withinOldLimit = from.plusDays(90);
        LocalDateTime beyondOldLimit = from.plusDays(300);

        assertDoesNotThrow(() -> support(false).requireValidRange(1L, "DAY", from, withinOldLimit));
        assertThrows(BusinessException.class,
                () -> support(false).requireValidRange(1L, "DAY", from, beyondOldLimit));
        assertDoesNotThrow(() -> support(true).requireValidRange(1L, "DAY", from, beyondOldLimit));
        assertThrows(BusinessException.class,
                () -> support(true).requireValidRange(1L, "DAY", from, from.plusDays(400)));
    }

    /**
     * 覆盖后 HOUR 粒度放宽到 31 天，超过仍拒绝。
     */
    @Test
    void relaxedHourRangeCappedAt31Days() {
        LocalDateTime from = LocalDateTime.of(2026, 1, 1, 0, 0);

        assertDoesNotThrow(() -> support(true).requireValidRange(1L, "HOUR", from, from.plusDays(20)));
        assertThrows(BusinessException.class,
                () -> support(true).requireValidRange(1L, "HOUR", from, from.plusDays(40)));
    }

    /**
     * 固定端点默认上限 366 天，覆盖后放宽到 1096 天；未覆盖时保持原上限。
     */
    @Test
    void relaxedFixedRangeOnlyWhenCovered() {
        LocalDateTime from = LocalDateTime.of(2025, 1, 1, 0, 0);
        LocalDateTime withinRelaxed = from.plusDays(900);

        assertThrows(BusinessException.class, () -> support(false).requireFixedRange(1L, from, withinRelaxed,
                AdminReportSupport.MAX_FIXED_RANGE_DAYS));
        assertDoesNotThrow(() -> support(true).requireFixedRange(1L, from, withinRelaxed,
                AdminReportSupport.MAX_FIXED_RANGE_DAYS));
        assertThrows(BusinessException.class, () -> support(true).requireFixedRange(1L, from, from.plusDays(1200),
                AdminReportSupport.MAX_FIXED_RANGE_DAYS));
    }

    /**
     * 范围指纹与窗口集合、映射的插入顺序无关，但会区分范围内容。
     */
    @Test
    void scopeFingerprintIsOrderIndependentAndDiscriminating() {
        ResolvedScope first = new ResolvedScope(List.of(3L, 1L), Map.of(1L, 10L, 3L, 30L), null);
        ResolvedScope second = new ResolvedScope(List.of(1L, 3L), Map.of(3L, 30L, 1L, 10L), null);
        ResolvedScope different = new ResolvedScope(List.of(1L, 2L), Map.of(1L, 10L, 2L, 20L), null);

        assertEquals(AdminReportSupport.scopeFingerprint(first), AdminReportSupport.scopeFingerprint(second));
        org.junit.jupiter.api.Assertions.assertNotEquals(AdminReportSupport.scopeFingerprint(first),
                AdminReportSupport.scopeFingerprint(different));
    }
}
