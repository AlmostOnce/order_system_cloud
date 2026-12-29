package com.hbue.ordering.statistics.model;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 统计服务本地持久化的退款完成事件事实。
 *
 * <p>{@code refundId} 主键与 {@code eventId} 唯一键共同承担消费幂等；{@code refundedAt}
 * 是退款完成时间，报表按该时间把退款金额落入区间，不回溯冲减原支付区间。
 * 表只追加不更新，重复消息一致时幂等吸收、不一致时拒绝并交由 MQ 重投排查。</p>
 */
@Data
@TableName("statistics_refund_events")
public class RefundEventDO {

    /**
     * 退款单主键，来自订单服务 order_refunds.refund_id，天然幂等键。
     */
    private Long refundId;

    /**
     * 稳定事件键，格式为 order-refunded:{refundId}。
     */
    private String eventId;

    /**
     * 所属订单主键快照，仅用于排查与对账。
     */
    private Long orderId;

    /**
     * 下单时所属窗口主键快照，用于按档口聚合退款。
     */
    private Long windowId;

    /**
     * 退款菜品主键快照。
     */
    private Long productId;

    /**
     * 退款菜品名称快照。
     */
    private String productName;

    /**
     * 退款份数。
     */
    private Integer quantity;

    /**
     * 退款金额，与订单/支付侧退款事实一致。
     */
    private BigDecimal amount;

    /**
     * 退款完成时间，按此时点归属统计区间。
     */
    private LocalDateTime refundedAt;

    /**
     * 接收时的消息契约版本。
     */
    private Integer eventVersion;

    /**
     * 统计服务首次保存事件的时间。
     */
    private LocalDateTime createdAt;
}
