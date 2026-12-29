package com.hbue.ordering.statistics.messaging;

import com.hbue.ordering.order.api.vo.OrderPaidSalesSnapshotVO;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * RocketMQ 已支付事件的统计侧反序列化契约。
 *
 * <p>V1 仅含订单 ID，历史兼容时由订单内部接口补齐；V2 自带完整购买快照但没有金额，
 * 仍需回读订单快照补金额；V3 自带金额与菜品快照；V4 在 V3 基础上追加支付渠道
 * {@code channelCode} 与每条明细的行金额 {@code lineAmount}，与 V3 共用
 * {@code order-paid-sales-v2} 主题，通过 {@code version} 字段区分。</p>
 *
 * <p>销量口径：事件在支付成功时投递且每单只投递一次，统计侧只累加原始购买份数（毛销量）；
 * 退款不会产生回冲事件，也不会减少已累计的销量或销售额。退款事实由独立主题
 * {@code order-refunded-v1} 承载，按退款完成时间单独统计。</p>
 */
public record SalesPaidEvent(int version, String eventId, Long orderId, LocalDateTime paidAt,
                             Long windowId, BigDecimal payableAmount, String channelCode, List<Item> items) {
    /**
     * Jackson 读取旧版仅含前三个字段的 JSON 时保留兼容入口。
     */
    public SalesPaidEvent(int version, String eventId, Long orderId) {
        this(version, eventId, orderId, null, null, null, null, List.of());
    }

    /**
     * 兼容 V1/V2/V3 反序列化时缺少 {@code channelCode} 字段的 JSON；Jackson 通过规范构造器
     * 注入缺失字段为 null，本构造器仅用于显式构造无渠道事件。
     */
    public SalesPaidEvent(int version, String eventId, Long orderId, LocalDateTime paidAt,
                          Long windowId, BigDecimal payableAmount, List<Item> items) {
        this(version, eventId, orderId, paidAt, windowId, payableAmount, null, items);
    }

    /**
     * 校验事件版本与稳定事件键。
     *
     * <p>V1 的快照字段必须全部为空；V2 的明细必须完整但允许金额为空；V3 的金额与每条明细必须完整；
     * V4 额外要求渠道编码非空且不超过 32 字符、每条明细的 {@code lineAmount} 非空且非负。
     * 历史版本不携带渠道与行金额时允许对应字段为 null，避免旧消息被误判为非法。</p>
     */
    public boolean valid() {
        if (orderId == null || orderId <= 0 || !("order-paid-sales:" + orderId).equals(eventId)) return false;
        if (version == 1) {
            return paidAt == null && windowId == null && payableAmount == null && channelCode == null
                    && (items == null || items.isEmpty());
        }
        if (version != 2 && version != 3 && version != 4) return false;
        if (paidAt == null || windowId == null || windowId <= 0 || items == null || items.isEmpty()) return false;
        if (version >= 3 && (payableAmount == null || payableAmount.signum() < 0)) return false;
        if (version == 4 && (channelCode == null || channelCode.isBlank() || channelCode.length() > 32)) return false;
        return items.stream().allMatch(item -> item != null && item.itemId() != null && item.itemId() > 0
                && item.productId() != null && item.productId() > 0 && item.productName() != null
                && !item.productName().isBlank() && item.productName().length() <= 255
                && item.quantity() != null && item.quantity() > 0
                // V4 要求每条明细都携带行金额；历史版本允许为空，由迁移或订单回读补齐。
                && (version != 4 || (item.lineAmount() != null && item.lineAmount().signum() >= 0)));
    }

    /**
     * 把当前契约的字段转换为投影服务可读取的快照模型。
     *
     * <p>V2 历史消息的 payableAmount 为 null，调用方必须改用订单内部接口回读快照，
     * 不能把空金额写成 0 后污染报表。V3/V4 的渠道与行金额按消息原样传递，缺失即为 null。</p>
     */
    public OrderPaidSalesSnapshotVO snapshot() {
        return new OrderPaidSalesSnapshotVO(orderId, paidAt, windowId, payableAmount, channelCode,
                items == null ? List.of() : items.stream()
                        .map(item -> new OrderPaidSalesSnapshotVO.Item(item.itemId(), item.productId(),
                                item.productName(), item.quantity(), item.lineAmount()))
                        .toList());
    }

    /**
     * 与订单服务 outbox 一致的单行菜品快照。
     *
     * @param itemId     订单明细主键
     * @param productId  菜品主键
     * @param productName 下单时菜名快照
     * @param quantity   购买份数
     * @param lineAmount 明细行金额；V1-V3 事件为 null
     */
    public record Item(Long itemId, Long productId, String productName, Integer quantity, BigDecimal lineAmount) {
    }
}
