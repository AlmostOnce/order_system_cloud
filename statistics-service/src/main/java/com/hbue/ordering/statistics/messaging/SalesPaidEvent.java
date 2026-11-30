package com.hbue.ordering.statistics.messaging;

import com.hbue.ordering.order.api.vo.OrderPaidSalesSnapshotVO;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * RocketMQ 已支付事件的统计侧反序列化契约。
 *
 * <p>V1 仅含订单 ID，历史兼容时由订单内部接口补齐；V2 自带完整购买快照但没有金额，
 * 仍需回读订单快照补金额；V3 自带金额与菜品快照，是新支付事件的唯一格式。</p>
 *
 * <p>销量口径：事件在支付成功时投递且每单只投递一次，统计侧只累加原始购买份数（毛销量）；
 * 退款不会产生回冲事件，也不会减少已累计的销量或销售额。推荐服务的热榜同步读取同一口径，
 * 因此本事件刻意不携带退款信息，退款口径变更只能由统计服务统一发布新契约。</p>
 */
public record SalesPaidEvent(int version, String eventId, Long orderId, LocalDateTime paidAt,
                             Long windowId, BigDecimal payableAmount, List<Item> items) {
    /**
     * Jackson 读取旧版仅含前三个字段的 JSON 时保留兼容入口。
     */
    public SalesPaidEvent(int version, String eventId, Long orderId) {
        this(version, eventId, orderId, null, null, null, List.of());
    }

    /**
     * 校验事件版本与稳定事件键；V1 的快照字段必须为空，V2 的明细必须完整但允许金额为空，
     * V3 的每条明细与金额都必须完整。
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
     * 把当前契约的字段转换为投影服务可读取的快照模型。
     *
     * <p>V2 历史消息的 payableAmount 为 null，调用方必须改用订单内部接口回读快照，
     * 不能把空金额写成 0 后污染报表。</p>
     */
    public OrderPaidSalesSnapshotVO snapshot() {
        return new OrderPaidSalesSnapshotVO(orderId, paidAt, windowId, payableAmount,
                items == null ? List.of() : items.stream()
                        .map(item -> new OrderPaidSalesSnapshotVO.Item(item.itemId(), item.productId(), item.productName(), item.quantity()))
                        .toList());
    }

    /**
     * 与订单服务 outbox 一致的单行菜品快照。
     */
    public record Item(Long itemId, Long productId, String productName, Integer quantity) {
    }
}
