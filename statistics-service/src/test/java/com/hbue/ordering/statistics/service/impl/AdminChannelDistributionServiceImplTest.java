package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.statistics.mapper.AdminSalesReportMapper;
import com.hbue.ordering.statistics.model.ChannelSalesAggregate;
import com.hbue.ordering.statistics.service.StatisticsPreAggregationService;
import com.hbue.ordering.statistics.service.impl.AdminReportSupport.ResolvedScope;
import com.hbue.ordering.statistics.vo.AdminChannelDistributionVO;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 支付渠道分布聚合与占比计算的单元测试。
 *
 * <p>覆盖无渠道记录归入 UNKNOWN、销售额占比两位小数、份数按渠道合并与空范围短路；
 * 不启动 Spring 容器、不连接数据库。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
class AdminChannelDistributionServiceImplTest {

    /**
     * 区间样本。
     */
    private static final LocalDateTime FROM = LocalDateTime.of(2026, 12, 1, 0, 0);

    /**
     * 区间终点样本。
     */
    private static final LocalDateTime TO = LocalDateTime.of(2026, 12, 2, 0, 0);

    /**
     * 构造金额聚合行。
     *
     * @param channel 渠道编码
     * @param orders  订单数
     * @param amount  金额
     * @return 聚合行
     */
    private static ChannelSalesAggregate money(String channel, long orders, String amount) {
        ChannelSalesAggregate row = new ChannelSalesAggregate();
        row.setChannelCode(channel);
        row.setOrderCount(orders);
        row.setGrossAmount(new BigDecimal(amount));
        return row;
    }

    /**
     * 构造份数聚合行。
     *
     * @param channel  渠道编码
     * @param quantity 份数
     * @return 聚合行
     */
    private static ChannelSalesAggregate quantity(String channel, long quantity) {
        ChannelSalesAggregate row = new ChannelSalesAggregate();
        row.setChannelCode(channel);
        row.setPaidQuantity(quantity);
        return row;
    }

    /**
     * 占比计算：正常按百分比两位小数，总金额为 0 时返回 0.00。
     */
    @Test
    void shareIsPercentageWithTwoDecimals() {
        assertEquals(new BigDecimal("60.00"),
                AdminChannelDistributionServiceImpl.share(new BigDecimal("60.00"), new BigDecimal("100.00")));
        assertEquals(new BigDecimal("33.33"),
                AdminChannelDistributionServiceImpl.share(new BigDecimal("1.00"), new BigDecimal("3.00")));
        assertEquals(new BigDecimal("0.00"),
                AdminChannelDistributionServiceImpl.share(new BigDecimal("10.00"), BigDecimal.ZERO));
        assertEquals("UNKNOWN", AdminChannelDistributionServiceImpl.normalizeChannel(null));
        assertEquals("UNKNOWN", AdminChannelDistributionServiceImpl.normalizeChannel(" "));
        assertEquals("WECHAT", AdminChannelDistributionServiceImpl.normalizeChannel(" WECHAT "));
    }

    /**
     * 多渠道聚合：无渠道归 UNKNOWN，份数按渠道合并，合计与占比正确。
     */
    @Test
    void mergesChannelAmountsAndQuantities() {
        AdminSalesReportMapper mapper = mock(AdminSalesReportMapper.class);
        AdminReportSupport support = mock(AdminReportSupport.class);
        when(support.resolveScope(1L, null, null)).thenReturn(new ResolvedScope(null, Map.of(), null));
        when(mapper.selectChannelSales(eq(FROM), eq(TO), any())).thenReturn(List.of(
                money("WECHAT", 2L, "60.00"),
                money(null, 1L, "40.00")));
        when(mapper.selectChannelQuantity(eq(FROM), eq(TO), any())).thenReturn(List.of(
                quantity("WECHAT", 5L),
                quantity("UNKNOWN", 1L)));

        AdminChannelDistributionServiceImpl service = new AdminChannelDistributionServiceImpl(mapper, support,
                mock(StatisticsPreAggregationService.class), mock(AdminReportCacheService.class));
        AdminChannelDistributionVO result = service.distribution(1L, null, null, FROM, TO);

        assertEquals(3L, result.totalOrderCount());
        assertEquals(new BigDecimal("100.00"), result.totalGrossAmount());
        assertEquals(2, result.channels().size());
        AdminChannelDistributionVO.ChannelRow wechat = result.channels().get(0);
        assertEquals("WECHAT", wechat.channelCode());
        assertEquals(2L, wechat.orderCount());
        assertEquals(new BigDecimal("60.00"), wechat.grossAmount());
        assertEquals(5L, wechat.paidQuantity());
        assertEquals(new BigDecimal("60.00"), wechat.share());
        AdminChannelDistributionVO.ChannelRow unknown = result.channels().get(1);
        assertEquals("UNKNOWN", unknown.channelCode());
        assertEquals(new BigDecimal("40.00"), unknown.share());
        assertEquals(1L, unknown.paidQuantity());
    }

    /**
     * 范围内没有档口时不执行聚合，直接返回空结果。
     */
    @Test
    void emptyScopeShortCircuits() {
        AdminSalesReportMapper mapper = mock(AdminSalesReportMapper.class);
        AdminReportSupport support = mock(AdminReportSupport.class);
        when(support.resolveScope(1L, null, null)).thenReturn(new ResolvedScope(List.of(), Map.of(), null));

        AdminChannelDistributionServiceImpl service = new AdminChannelDistributionServiceImpl(mapper, support,
                mock(StatisticsPreAggregationService.class), mock(AdminReportCacheService.class));
        AdminChannelDistributionVO result = service.distribution(1L, null, null, FROM, TO);

        assertTrue(result.channels().isEmpty());
        assertEquals(0L, result.totalOrderCount());
        assertEquals(new BigDecimal("0.00"), result.totalGrossAmount());
    }
}
