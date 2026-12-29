package com.hbue.ordering.order.refund;

import lombok.Data;

/**
 * 退款事件 outbox 扫描行。
 *
 * <p>只承载发布器需要的三列：稳定事件键、退款主键与序列化后的消息载荷；
 * 重试次数与下次尝试时间由 SQL 维护，不进入内存模型。</p>
 */
@Data
public class RefundOutboxRow {

    /**
     * 稳定事件键 {@code order-refunded:{refundId}}。
     */
    private String eventId;

    /**
     * 退款主键，用于发布前核对载荷与行一致。
     */
    private Long refundId;

    /**
     * JSON 序列化后的事件载荷。
     */
    private String payload;
}
