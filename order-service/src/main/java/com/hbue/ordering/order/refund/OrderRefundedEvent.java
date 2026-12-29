package com.hbue.ordering.order.refund;

import com.hbue.ordering.order.model.OrderDO;
import com.hbue.ordering.order.model.OrderRefundDO;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单服务发布给统计服务的退款完成事件（V1）。
 *
 * <p>只有退款工作流确认资金与必要库存步骤并落为 {@code SUCCESS} 时才写入本地 outbox，
 * 同一退款主键只产生一条事件。事件只携带统计退款金额与份数所需的快照：退款主键、订单主键、
 * 下单窗口、菜品主键与名称快照、退款份数、退款金额与退款完成时间；不含用户标识、退款原因、
 * 支付单号或任何支付凭证。</p>
 *
 * @param version    事件契约版本，当前固定为 1
 * @param eventId    稳定事件键 {@code order-refunded:{refundId}}，也是消费端幂等来源
 * @param refundId   退款主键，天然幂等键
 * @param orderId    来源订单主键，仅用于排查与对账
 * @param windowId   下单窗口主键快照，统计按窗口归属
 * @param productId  菜品主键快照
 * @param productName 退款时菜品名称快照
 * @param quantity   退款份数
 * @param amount     退款金额
 * @param refundedAt 退款完成时间（本地事务置 SUCCESS 的时刻）
 */
public record OrderRefundedEvent(
        int version,
        String eventId,
        Long refundId,
        Long orderId,
        Long windowId,
        Long productId,
        String productName,
        Integer quantity,
        BigDecimal amount,
        LocalDateTime refundedAt
) {

    /**
     * 从退款单与订单事实创建 V1 退款事件。
     *
     * @param refund     已置为 SUCCESS 的退款单
     * @param order      退款所属订单，用于读取下单窗口快照
     * @param refundedAt 退款完成时间
     * @return 退款事件
     */
    public static OrderRefundedEvent of(OrderRefundDO refund, OrderDO order, LocalDateTime refundedAt) {
        return new OrderRefundedEvent(1, "order-refunded:" + refund.getRefundId(), refund.getRefundId(),
                refund.getOrderId(), order.getWindowId(), refund.getProductId(), refund.getProductName(),
                refund.getQuantity(), refund.getAmount(), refundedAt);
    }

    /**
     * 校验版本、稳定事件键与业务快照，拒绝把损坏或越界数据写入 outbox。
     *
     * @return true 表示事件可安全发布
     */
    public boolean valid() {
        return version == 1
                && refundId != null && refundId > 0
                && orderId != null && orderId > 0
                && windowId != null && windowId > 0
                && productId != null && productId > 0
                && productName != null && !productName.isBlank() && productName.length() <= 255
                && quantity != null && quantity > 0
                && amount != null && amount.signum() >= 0
                && refundedAt != null
                && ("order-refunded:" + refundId).equals(eventId);
    }
}
