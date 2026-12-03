package com.hbue.ordering.order.vo;

/**
 * 档口订单待办计数。
 *
 * <p>只统计已支付且仍在履约中的订单，按状态拆分，供工作台待办卡使用。
 * 计数与订单队列使用同一数据范围：传入 {@code windowId} 时只统计该档口，
 * 不传时汇总操作者全部授权档口。已完成、已取消与已退款不进入任何字段。</p>
 *
 * @param windowId      请求指定的档口；汇总多个档口时回显为 null
 * @param paid          已支付、等待接单的订单数
 * @param preparing     制作中的订单数
 * @param waitingPickup 待取货的订单数
 * @author order-system
 * @date 2026-12-03
 */
public record OrderQueueSummaryVO(
        Long windowId,
        long paid,
        long preparing,
        long waitingPickup
) {
}
