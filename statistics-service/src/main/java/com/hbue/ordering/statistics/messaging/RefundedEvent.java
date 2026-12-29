package com.hbue.ordering.statistics.messaging;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * RocketMQ 退款完成事件的统计侧反序列化契约。
 *
 * <p>事件由订单服务在退款单置为 SUCCESS 的同一本地事务写入 outbox 后发布到
 * {@code order-refunded-v1}；事件体只含订单、档口、菜品、份数、金额与退款完成时间，
 * 不含用户 ID、支付单号与退款原因，统计侧不保存任何可识别到个人的字段。</p>
 *
 * <p>幂等键为 {@code refundId}（主键）与 {@code eventId}（唯一键，
 * 固定格式 {@code order-refunded:{refundId}}）；统计口径按 {@code refundedAt}
 * 落入区间，不冲减原支付所在区间的销售额。</p>
 *
 * @param version     事件格式版本，当前仅支持 1
 * @param eventId     稳定事件键：order-refunded:{refundId}
 * @param refundId    退款单主键，天然幂等键
 * @param orderId     所属订单主键
 * @param windowId    下单时所属窗口主键快照
 * @param productId   退款菜品主键
 * @param productName 退款菜品名称快照
 * @param quantity    退款份数
 * @param amount      退款金额
 * @param refundedAt  退款完成时间（退款单置 SUCCESS 的时刻）
 */
public record RefundedEvent(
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
     * 校验事件完整性与稳定事件键。
     *
     * <p>任一字段缺失或越界都视为非法消息：直接抛出异常交由 Broker 重投与死信，
     * 绝不把不完整退款写入事实表污染净额统计。</p>
     *
     * @return true 表示事件可以进入幂等落库流程
     */
    public boolean valid() {
        if (version != 1) {
            return false;
        }
        if (refundId == null || refundId <= 0 || !("order-refunded:" + refundId).equals(eventId)) {
            return false;
        }
        if (orderId == null || orderId <= 0 || windowId == null || windowId <= 0
                || productId == null || productId <= 0) {
            return false;
        }
        if (productName == null || productName.isBlank() || productName.length() > 255) {
            return false;
        }
        if (quantity == null || quantity <= 0) {
            return false;
        }
        if (amount == null || amount.signum() < 0) {
            return false;
        }
        return refundedAt != null;
    }
}
