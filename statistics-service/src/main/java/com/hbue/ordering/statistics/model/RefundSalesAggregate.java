package com.hbue.ordering.statistics.model;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 经营报表按档口聚合的退款中间结果。
 *
 * <p>不是数据库实体，只承接 {@code statistics_refund_events} 按 {@code window_id} 分组后的投影列：
 * 退款金额合计与退款订单数（按 order_id 去重）。使用包装类型区分「未查询到」与真实零值。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Data
public class RefundSalesAggregate {

    /**
     * 档口 ID（退款事件携带的下单时窗口快照）。
     */
    private Long windowId;

    /**
     * 区间内完成退款的金额合计。
     */
    private BigDecimal refundAmount;

    /**
     * 区间内发生退款的订单数（按 order_id 去重）。
     */
    private Long refundOrderCount;
}
