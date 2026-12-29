package com.hbue.ordering.statistics.vo;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 概览响应附带的环比基期标量。
 *
 * <p>只携带与主区间可比的四个汇总值，不返回基期档口明细与趋势；基期区间由服务端按
 * 主区间等长平移得到，口径与主报表一致。</p>
 *
 * @param label              固定为 {@code PREVIOUS}
 * @param from               基期起点（含）
 * @param to                 基期终点（不含）
 * @param orderCount         基期内已支付订单数
 * @param grossAmount        基期内应付金额合计
 * @param averageOrderAmount 基期客单价；无订单时为零
 * @param paidQuantity       基期内菜品原始购买份数
 * @author order-system
 * @date 2026-12-29
 */
public record AdminOverviewComparisonVO(
        String label,
        LocalDateTime from,
        LocalDateTime to,
        long orderCount,
        BigDecimal grossAmount,
        BigDecimal averageOrderAmount,
        long paidQuantity
) {
}
