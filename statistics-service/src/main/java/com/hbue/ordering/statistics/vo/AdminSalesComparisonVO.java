package com.hbue.ordering.statistics.vo;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 经营报表中的一个对比口径（环比或同比基期）。
 *
 * <p>与主报表同结构，便于前端把「本期 / 上期 / 去年同期」放在同一套表格与图表里对照。
 * 基期区间由服务端按主区间平移得到：{@code PREVIOUS} 取等长上一个周期，
 * {@code YEAR} 取去年同期，口径与主报表完全一致。退款同样按基期内的退款完成时间统计，
 * {@code netAmount} 为基期销售额减基期退款金额。</p>
 *
 * @param label              对比口径标识：{@code PREVIOUS} 或 {@code YEAR}
 * @param from               基期起点（含）
 * @param to                 基期终点（不含）
 * @param orderCount         基期内已支付订单数
 * @param grossAmount        基期内应付金额合计
 * @param averageOrderAmount 基期客单价
 * @param paidQuantity       基期内菜品原始购买份数
 * @param windows            基期按档口拆分的明细，按销售额降序
 * @param restaurants        基期按食堂拆分的汇总，按销售额降序
 * @param trend              基期按同一粒度拆分的流水趋势，按时间升序
 * @param refundAmount       基期内完成退款的金额合计
 * @param refundOrderCount   基期内发生退款的订单数（按订单去重）
 * @param netAmount          基期内净额 = grossAmount − refundAmount
 * @author order-system
 * @date 2026-11-30
 */
public record AdminSalesComparisonVO(
        String label,
        LocalDateTime from,
        LocalDateTime to,
        long orderCount,
        BigDecimal grossAmount,
        BigDecimal averageOrderAmount,
        long paidQuantity,
        List<AdminSalesWindowVO> windows,
        List<AdminSalesRestaurantVO> restaurants,
        List<SalesTrendPointVO> trend,
        BigDecimal refundAmount,
        long refundOrderCount,
        BigDecimal netAmount
) {
}
