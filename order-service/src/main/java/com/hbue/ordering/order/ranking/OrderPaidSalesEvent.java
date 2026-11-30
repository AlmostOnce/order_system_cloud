package com.hbue.ordering.order.ranking;

import com.hbue.ordering.order.model.OrderDO;
import com.hbue.ordering.order.model.OrderItemDO;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单服务发布给统计服务的销量事件。
 *
 * <p>V2 携带订单在支付时固化的 paid_at、窗口和菜品原始购买快照，使消费者不必逐笔查询订单库；
 * V3 在此基础上增加应付金额 payableAmount，让统计服务可以独立输出销售额，而无需跨库读取订单。
 * V1 的三字段构造器只用于读取历史 outbox，统计服务会通过受内部令牌保护的只读接口补齐事实。
 * 事件不含用户身份、支付密码、支付凭证或支付流水号。</p>
 */
public record OrderPaidSalesEvent(int version, String eventId, Long orderId, LocalDateTime paidAt,
                                  Long windowId, BigDecimal payableAmount, List<Item> items) {
    /**
     * 兼容反序列化及已有 V1/V2 outbox 的构造形式；新写入必须使用 {@link #of(OrderDO, List)}。
     *
     * <p>V2 历史消息没有金额字段，Jackson 反序列化后此处为 null，由下游回读订单快照补齐。</p>
     */
    public OrderPaidSalesEvent(int version, String eventId, Long orderId) {
        this(version, eventId, orderId, null, null, null, List.of());
    }

    /**
     * 创建兼容旧版 ID-only 消息的事件对象。
     */
    public static OrderPaidSalesEvent of(Long orderId) {
        return new OrderPaidSalesEvent(1, "order-paid-sales:" + orderId, orderId);
    }

    /**
     * 从订单库同事务读到的支付事实和菜品快照创建完整 V3 事件。
     *
     * <p>金额直接取订单表的 payable_amount 快照，保证统计服务与订单服务使用同一口径；
     * 退款不会产生新事件，也不会修改本事件中的金额。</p>
     */
    public static OrderPaidSalesEvent of(OrderDO order, List<OrderItemDO> orderItems) {
        List<Item> snapshot = orderItems.stream()
                .map(item -> new Item(item.getItemId(), item.getProductId(), item.getProductNameSnapshot(), item.getQuantity()))
                .toList();
        return new OrderPaidSalesEvent(3, "order-paid-sales:" + order.getOrderId(), order.getOrderId(),
                order.getPaidAt(), order.getWindowId(), order.getPayableAmount(), snapshot);
    }

    /**
     * 校验事件版本、稳定幂等键及快照字段，拒绝把损坏消息写入统计事实表。
     *
     * <p>V2 允许金额为空以兼容部署前已写入 outbox 的历史消息；V3 必须携带非负金额，
     * 否则统计报表会缺少权威金额数据。</p>
     */
    public boolean valid() {
        if (orderId == null || orderId <= 0 || !("order-paid-sales:" + orderId).equals(eventId)) return false;
        if (version == 1) return paidAt == null && windowId == null && payableAmount == null
                && (items == null || items.isEmpty());
        if (version != 2 && version != 3) return false;
        if (paidAt == null || windowId == null || windowId <= 0 || items == null || items.isEmpty()) return false;
        if (version == 3 && (payableAmount == null || payableAmount.signum() < 0)) return false;
        return items.stream().allMatch(item -> item != null && item.itemId() != null && item.itemId() > 0
                && item.productId() != null && item.productId() > 0 && item.productName() != null
                && !item.productName().isBlank() && item.productName().length() <= 255
                && item.quantity() != null && item.quantity() > 0);
    }

    /**
     * 不受后续退款改变的单行订单菜品购买快照。
     */
    public record Item(Long itemId, Long productId, String productName, Integer quantity) {
    }
}
