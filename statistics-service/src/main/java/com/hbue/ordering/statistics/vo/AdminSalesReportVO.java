package com.hbue.ordering.statistics.vo;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端经营报表响应。
 *
 * <p>汇总值与分档口明细来自同一次统计库聚合：{@code orderCount}、{@code grossAmount}、
 * {@code paidQuantity} 是明细的合计，{@code averageOrderAmount} 由服务端按
 * “销售额 ÷ 订单数”计算并保留两位小数。统计口径以首次支付时间落区间，退款不冲减。</p>
 *
 * <p>退款口径按退款完成时间（{@code refunded_at}）落入区间，与支付口径并行展示：
 * {@code refundAmount} 为区间内完成退款的金额合计，{@code refundOrderCount} 为区间内
 * 发生退款的订单数（按订单去重），{@code netAmount = grossAmount − refundAmount}。
 * 跨期退款可能让净额明显低于销售额甚至为负，属于现金口径的正常现象，不视为数据错误。</p>
 *
 * <p>{@code comparisons} 是请求 {@code compare} 时附带的环比 / 同比基期数据，
 * 让「本期 — 上期 — 去年同期」在同一次请求里返回，前端不必再发多次查询去拼对比。
 * 未请求对比时为空列表。</p>
 *
 * @param from               区间起点（含）
 * @param to                 区间终点（不含）
 * @param windowId           请求指定的档口；按范围汇总时为 null
 * @param orderCount         区间内已支付订单总数
 * @param grossAmount        区间内应付金额合计
 * @param averageOrderAmount 客单价；无订单时为零
 * @param paidQuantity       区间内菜品原始购买份数
 * @param windows            按档口拆分的明细，按销售额降序
 * @param restaurants        按食堂拆分的汇总，按销售额降序；服务端归组，前端不再自行聚合
 * @param trend              按请求时间粒度拆分的流水趋势，按时间升序
 * @param comparisons        环比 / 同比基期，按请求顺序返回
 * @param refundAmount       区间内完成退款的金额合计
 * @param refundOrderCount   区间内发生退款的订单数（按订单去重）
 * @param netAmount          区间内净额 = grossAmount − refundAmount
 * @author order-system
 * @date 2026-11-30
 */
public record AdminSalesReportVO(
        LocalDateTime from,
        LocalDateTime to,
        Long windowId,
        long orderCount,
        BigDecimal grossAmount,
        BigDecimal averageOrderAmount,
        long paidQuantity,
        List<AdminSalesWindowVO> windows,
        List<AdminSalesRestaurantVO> restaurants,
        List<SalesTrendPointVO> trend,
        List<AdminSalesComparisonVO> comparisons,
        BigDecimal refundAmount,
        long refundOrderCount,
        BigDecimal netAmount
) {
}
