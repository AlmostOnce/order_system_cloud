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
 * V3 在此基础上增加应付金额 payableAmount，让统计服务可以独立输出销售额，而无需跨库读取订单；
 * V4 再增加支付渠道 channelCode 与每条明细的行金额 lineAmount，使统计服务可独立输出
 * 菜品销售额与渠道分布。V4 与 V3 共用同一主题，通过 {@code version} 字段区分。</p>
 *
 * <p>V1 的三字段构造器只用于读取历史 outbox，统计服务会通过受内部令牌保护的只读接口补齐事实。
 * 事件不含用户身份、支付密码、支付凭证或支付流水号。</p>
 *
 * @param version       事件契约版本：1/2/3/4
 * @param eventId       稳定事件键 {@code order-paid-sales:{orderId}}
 * @param orderId       来源订单主键
 * @param paidAt        首次支付成功时间
 * @param windowId      下单档口主键快照
 * @param payableAmount 订单应付金额快照；V3/V4 必填
 * @param channelCode   首次支付渠道编码快照；V4 必填，历史 V3 及更早为空
 * @param items         下单菜品快照；V4 起每条带 lineAmount
 */
public record OrderPaidSalesEvent(int version, String eventId, Long orderId, LocalDateTime paidAt,
                                  Long windowId, BigDecimal payableAmount, String channelCode, List<Item> items) {

    /**
     * 兼容反序列化及已有 V1/V2 outbox 的构造形式；新写入必须使用 {@link #of(OrderDO, List)}。
     *
     * <p>V2 历史消息没有金额字段，Jackson 反序列化后此处为 null，由下游回读订单快照补齐。</p>
     */
    public OrderPaidSalesEvent(int version, String eventId, Long orderId) {
        this(version, eventId, orderId, null, null, null, null, List.of());
    }

    /**
     * 创建兼容旧版 ID-only 消息的事件对象。
     */
    public static OrderPaidSalesEvent of(Long orderId) {
        return new OrderPaidSalesEvent(1, "order-paid-sales:" + orderId, orderId);
    }

    /**
     * 从订单库同事务读到的支付事实和菜品快照创建事件。
     *
     * <p>金额直接取订单表的 payable_amount 快照，保证统计服务与订单服务使用同一口径；
     * 退款不会产生新事件，也不会修改本事件中的金额。</p>
     *
     * <p>当订单有支付渠道快照且每条明细都有非负行金额时发布 V4；历史订单、旧回调未带渠道
     * 或明细缺行金额时退回 V3，保证支付确认永远不会因统计扩展字段缺失而失败。</p>
     */
    public static OrderPaidSalesEvent of(OrderDO order, List<OrderItemDO> orderItems) {
        String channel = normalizeChannel(order.getPayChannel());
        boolean v4 = channel != null && orderItems.stream().allMatch(item ->
                item != null && item.getLineAmount() != null && item.getLineAmount().signum() >= 0);
        List<Item> snapshot = orderItems.stream()
                .map(item -> new Item(item.getItemId(), item.getProductId(), item.getProductNameSnapshot(),
                        item.getQuantity(), item.getLineAmount()))
                .toList();
        if (v4) {
            return new OrderPaidSalesEvent(4, "order-paid-sales:" + order.getOrderId(), order.getOrderId(),
                    order.getPaidAt(), order.getWindowId(), order.getPayableAmount(), channel, snapshot);
        }
        // 退回 V3 时渠道与行金额一律置空，避免同一版本内出现「部分字段有值」的不一致载荷。
        List<Item> v3Items = snapshot.stream()
                .map(item -> new Item(item.itemId(), item.productId(), item.productName(), item.quantity(), null))
                .toList();
        return new OrderPaidSalesEvent(3, "order-paid-sales:" + order.getOrderId(), order.getOrderId(),
                order.getPaidAt(), order.getWindowId(), order.getPayableAmount(), null, v3Items);
    }

    /**
     * 规范化支付渠道编码：去空白并转大写，空值返回 null。
     *
     * @param raw 原始渠道编码
     * @return 规范化后的渠道或 null
     */
    private static String normalizeChannel(String raw) {
        if (raw == null) return null;
        String normalized = raw.trim().toUpperCase(java.util.Locale.ROOT);
        return normalized.isEmpty() ? null : normalized;
    }

    /**
     * 校验事件版本、稳定幂等键及快照字段，拒绝把损坏消息写入统计事实表。
     *
     * <p>V2 允许金额为空以兼容部署前已写入 outbox 的历史消息；V3 必须携带非负金额，
     * 否则统计报表会缺少权威金额数据；V4 还要求渠道编码非空且每条明细行金额非负。</p>
     */
    public boolean valid() {
        if (orderId == null || orderId <= 0 || !("order-paid-sales:" + orderId).equals(eventId)) return false;
        if (version == 1) return paidAt == null && windowId == null && payableAmount == null
                && channelCode == null && (items == null || items.isEmpty());
        if (version != 2 && version != 3 && version != 4) return false;
        if (paidAt == null || windowId == null || windowId <= 0 || items == null || items.isEmpty()) return false;
        if ((version == 3 || version == 4) && (payableAmount == null || payableAmount.signum() < 0)) return false;
        if (version == 4) {
            if (channelCode == null || channelCode.isBlank() || channelCode.length() > 32) return false;
            if (!items.stream().allMatch(item -> item != null && item.lineAmount() != null
                    && item.lineAmount().signum() >= 0)) return false;
        }
        return items.stream().allMatch(item -> item != null && item.itemId() != null && item.itemId() > 0
                && item.productId() != null && item.productId() > 0 && item.productName() != null
                && !item.productName().isBlank() && item.productName().length() <= 255
                && item.quantity() != null && item.quantity() > 0);
    }

    /**
     * 不受后续退款改变的单行订单菜品购买快照。
     *
     * @param itemId      订单明细主键
     * @param productId   菜品主键快照
     * @param productName 菜品名称快照
     * @param quantity    原始购买份数
     * @param lineAmount  下单时固化的行金额快照；V1-V3 为空，V4 必填
     */
    public record Item(Long itemId, Long productId, String productName, Integer quantity, BigDecimal lineAmount) {
    }
}
