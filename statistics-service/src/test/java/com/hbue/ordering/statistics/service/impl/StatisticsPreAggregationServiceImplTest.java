package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.statistics.mapper.StatisticsPreAggregationMapper;
import com.hbue.ordering.statistics.model.PreAggMetaDO;
import com.hbue.ordering.statistics.model.WindowSalesAggregate;
import com.hbue.ordering.statistics.service.StatisticsPreAggregationService.Granularity;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 预聚合覆盖判断与周期键选择的单元测试。
 *
 * <p>覆盖自然日/自然月对齐判定、物化范围边界（早于起始日或晚于最晚物化日次日零点均不覆盖）、
 * 非零点区间不覆盖、未覆盖读取直接抛异常，以及 DAY/MONTH 周期键正确传入 Mapper；
 * 不启动 Spring 容器、不连接数据库。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
class StatisticsPreAggregationServiceImplTest {

    /**
     * 构造元数据替身：已物化 2026-12-01 至 2026-12-31。
     *
     * @param mapper Mapper 替身
     */
    private static void stubMeta(StatisticsPreAggregationMapper mapper) {
        PreAggMetaDO meta = new PreAggMetaDO();
        meta.setMetaId(1);
        meta.setFirstMaterializedDate(LocalDate.of(2026, 12, 1));
        meta.setLastMaterializedDate(LocalDate.of(2026, 12, 31));
        when(mapper.selectMeta()).thenReturn(meta);
    }

    /**
     * 区间端点与物化范围判定：零点对齐且在范围内才覆盖，月对齐返回 MONTH。
     */
    @Test
    void granularityRequiresMidnightAndCoveredRange() {
        StatisticsPreAggregationMapper mapper = mock(StatisticsPreAggregationMapper.class);
        stubMeta(mapper);
        StatisticsPreAggregationServiceImpl service = new StatisticsPreAggregationServiceImpl(mapper);

        assertEquals(Granularity.DAY, service.granularity(
                LocalDateTime.of(2026, 12, 1, 0, 0), LocalDateTime.of(2026, 12, 10, 0, 0)));
        assertEquals(Granularity.MONTH, service.granularity(
                LocalDateTime.of(2026, 12, 1, 0, 0), LocalDateTime.of(2027, 1, 1, 0, 0)));
        // 端点带时分秒时不能按自然日/月切分，必须回退实时明细。
        assertEquals(Granularity.NONE, service.granularity(
                LocalDateTime.of(2026, 12, 1, 1, 0), LocalDateTime.of(2026, 12, 10, 0, 0)));
        // 早于最早物化日或晚于最晚物化日次日零点均未覆盖。
        assertEquals(Granularity.NONE, service.granularity(
                LocalDateTime.of(2026, 11, 30, 0, 0), LocalDateTime.of(2026, 12, 10, 0, 0)));
        assertEquals(Granularity.NONE, service.granularity(
                LocalDateTime.of(2026, 12, 1, 0, 0), LocalDateTime.of(2027, 1, 2, 0, 0)));
        assertFalse(service.isCovered(LocalDateTime.of(2026, 12, 1, 0, 0), LocalDateTime.of(2027, 1, 2, 0, 0)));
        assertTrue(service.isCovered(LocalDateTime.of(2026, 12, 1, 0, 0), LocalDateTime.of(2027, 1, 1, 0, 0)));
    }

    /**
     * 元数据缺失时一律不覆盖，报表继续走实时明细。
     */
    @Test
    void missingMetaIsNeverCovered() {
        StatisticsPreAggregationMapper mapper = mock(StatisticsPreAggregationMapper.class);
        when(mapper.selectMeta()).thenReturn(null);
        StatisticsPreAggregationServiceImpl service = new StatisticsPreAggregationServiceImpl(mapper);

        assertFalse(service.isCovered(LocalDateTime.of(2026, 12, 1, 0, 0), LocalDateTime.of(2026, 12, 10, 0, 0)));
    }

    /**
     * 未覆盖区间调用预聚合读取直接抛异常，避免返回空列表被误读为零成交。
     */
    @Test
    void uncoveredReadFailsLoudly() {
        StatisticsPreAggregationMapper mapper = mock(StatisticsPreAggregationMapper.class);
        stubMeta(mapper);
        StatisticsPreAggregationServiceImpl service = new StatisticsPreAggregationServiceImpl(mapper);

        assertThrows(IllegalStateException.class, () -> service.salesByWindow(
                LocalDateTime.of(2026, 12, 1, 1, 0), LocalDateTime.of(2026, 12, 10, 0, 0), null));
    }

    /**
     * 日对齐区间使用 DAY 键，月对齐区间使用 MONTH 键并正确生成开区间上界。
     */
    @Test
    void periodKeysFollowGranularity() {
        StatisticsPreAggregationMapper mapper = mock(StatisticsPreAggregationMapper.class);
        stubMeta(mapper);
        when(mapper.selectSalesByWindow(any(), any(), any(), any())).thenReturn(List.<WindowSalesAggregate>of());
        StatisticsPreAggregationServiceImpl service = new StatisticsPreAggregationServiceImpl(mapper);

        service.salesByWindow(LocalDateTime.of(2026, 12, 1, 0, 0), LocalDateTime.of(2026, 12, 5, 0, 0), List.of(3L));
        service.salesByWindow(LocalDateTime.of(2026, 12, 1, 0, 0), LocalDateTime.of(2027, 1, 1, 0, 0), List.of(3L));

        org.mockito.Mockito.verify(mapper).selectSalesByWindow(
                eq(StatisticsPreAggregationWriter.PERIOD_DAY), eq("2026-12-01"), eq("2026-12-05"), eq(List.of(3L)));
        org.mockito.Mockito.verify(mapper).selectSalesByWindow(
                eq(StatisticsPreAggregationWriter.PERIOD_MONTH), eq("2026-12"), eq("2027-01"), eq(List.of(3L)));
    }
}
