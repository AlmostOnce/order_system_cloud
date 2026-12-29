package com.hbue.ordering.statistics.vo;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端轻量概览响应，供运营工作台首页使用。
 *
 * <p>与完整经营报表共用同一套聚合口径与数据范围，但只返回标量指标、趋势、销售额最高的
 * 若干档口以及可选的环比标量，不返回全量档口明细与对比基期的明细/趋势，减少首页请求的
 * 传输与前端计算。所有数值由统计服务聚合，前端只负责展示。</p>
 *
 * @param from               区间起点（含）
 * @param to                 区间终点（不含）
 * @param windowId           请求指定的单档口；按范围汇总时为 null
 * @param orderCount         区间内已支付订单数
 * @param grossAmount        区间内应付金额合计
 * @param averageOrderAmount 客单价；无订单时为零
 * @param paidQuantity       区间内菜品原始购买份数
 * @param trend              按请求粒度拆分的趋势，按时间升序
 * @param topWindows         销售额最高的档口，按销售额降序，最多由 topLimit 指定
 * @param comparison         环比标量；未请求或没有上一周期时为 null
 * @author order-system
 * @date 2026-12-29
 */
public record AdminOverviewVO(
        LocalDateTime from,
        LocalDateTime to,
        Long windowId,
        long orderCount,
        BigDecimal grossAmount,
        BigDecimal averageOrderAmount,
        long paidQuantity,
        List<SalesTrendPointVO> trend,
        List<TopWindow> topWindows,
        AdminOverviewComparisonVO comparison
) {
    /**
     * 概览中销售额靠前的档口摘要。
     *
     * @param windowId    档口 ID
     * @param windowName  档口名称；商品服务暂不可用时为 null
     * @param grossAmount 区间内应付金额合计
     */
    public record TopWindow(Long windowId, String windowName, BigDecimal grossAmount) {
    }
}
