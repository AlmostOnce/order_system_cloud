package com.hbue.ordering.statistics.service;

import com.hbue.ordering.statistics.messaging.RefundedEvent;

/**
 * 退款事件投影写入服务。
 *
 * <p>负责把 {@code order-refunded-v1} 消费到的退款完成事件幂等落库到
 * {@code statistics_refund_events}；报表读取退款聚合时只依赖本事实表，不跨库查询订单库。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
public interface RefundProjectionService {

    /**
     * 幂等保存一条退款完成事件。
     *
     * <p>首次写入直接成功；重复消息必须与已存事实逐字段一致，否则抛出异常交给 Broker 重投与死信，
     * 不静默覆盖既有事实。</p>
     *
     * @param event 已通过消息反序列化的退款事件
     * @throws IllegalArgumentException 事件字段不完整或事件键不合法
     * @throws IllegalStateException    同一退款单对应了不同退款事实
     */
    void record(RefundedEvent event);
}
