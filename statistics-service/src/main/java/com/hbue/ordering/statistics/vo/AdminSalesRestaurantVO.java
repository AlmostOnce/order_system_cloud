package com.hbue.ordering.statistics.vo;

import java.math.BigDecimal;

/**
 * 经营报表中单个食堂的聚合行。
 *
 * <p>由服务端把档口明细按 {@code restaurantId} 归组得到，金额、订单数、份数、退款金额求和后
 * 再按「金额 ÷ 订单数」计算客单价。{@code restaurantId} 为 null 表示档口暂时没有
 * 食堂归属，前端按「未归属食堂」展示；食堂名称补全失败时 {@code restaurantName} 为 null，
 * 前端回落展示编号，不影响聚合数值。</p>
 *
 * @param restaurantId       所属食堂 ID；档口无食堂归属时为 null
 * @param restaurantName     食堂名称；商品服务暂不可用时为 null
 * @param orderCount         区间内已支付订单数
 * @param grossAmount        区间内应付金额合计
 * @param averageOrderAmount 该食堂客单价；无订单时为零
 * @param paidQuantity       区间内菜品原始购买份数
 * @param refundAmount       区间内完成退款的金额合计
 * @param netAmount          区间内净额 = grossAmount − refundAmount
 * @author order-system
 * @date 2026-12-29
 */
public record AdminSalesRestaurantVO(
        Long restaurantId,
        String restaurantName,
        long orderCount,
        BigDecimal grossAmount,
        BigDecimal averageOrderAmount,
        long paidQuantity,
        BigDecimal refundAmount,
        BigDecimal netAmount
) {
}
