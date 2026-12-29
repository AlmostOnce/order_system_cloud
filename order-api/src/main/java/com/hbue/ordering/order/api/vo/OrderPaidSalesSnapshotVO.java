package com.hbue.ordering.order.api.vo;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单服务提供给受信任统计服务的最小已支付快照。
 *
 * <p>快照仅包含统计销量与销售额所需的订单支付时间、窗口、应付金额、支付渠道和下单菜品
 * 原始份数及行金额，不包含用户身份、支付密码或支付凭证；商品名称保留订单创建时的快照，
 * 避免目录改名改变历史排行。</p>
 *
 * <p>V4 契约新增的 {@code channelCode} 与明细 {@code lineAmount} 对历史订单可能为空：
 * 统计服务据此区分「真实为零」与「历史缺失」，不得把空值当 0 写入完整数据。</p>
 *
 * @param orderId       订单主键，用作统计事件幂等来源
 * @param paidAt        首次支付成功时间，统计区间归属依据
 * @param windowId      下单窗口主键
 * @param payableAmount 订单应付金额，退款不冲减的销售额口径
 * @param channelCode   首次支付渠道编码快照；历史订单未回填时为 null
 * @param items         下单时的菜品明细快照
 */
public record OrderPaidSalesSnapshotVO(
        Long orderId,
        LocalDateTime paidAt,
        Long windowId,
        BigDecimal payableAmount,
        String channelCode,
        List<Item> items
) {

    /**
     * 兼容旧调用方的构造：没有渠道快照时渠道为 null。
     *
     * @param orderId       订单主键
     * @param paidAt        首次支付成功时间
     * @param windowId      下单窗口主键
     * @param payableAmount 订单应付金额
     * @param items         菜品明细快照
     */
    public OrderPaidSalesSnapshotVO(Long orderId, LocalDateTime paidAt, Long windowId,
                                    BigDecimal payableAmount, List<Item> items) {
        this(orderId, paidAt, windowId, payableAmount, null, items);
    }

    /**
     * 单条订单菜品快照，不因后续退款修改原始购买数量。
     *
     * @param itemId      订单明细主键
     * @param productId   下单时菜品主键
     * @param productName 下单时菜品名称快照
     * @param quantity    原始购买份数
     * @param lineAmount  下单时固化的行金额快照；历史缺失时为 null
     */
    public record Item(Long itemId, Long productId, String productName, Integer quantity,
                       BigDecimal lineAmount) {

        /**
         * 兼容旧调用方的构造：没有行金额快照时金额为 null。
         *
         * @param itemId      订单明细主键
         * @param productId   下单时菜品主键
         * @param productName 下单时菜品名称快照
         * @param quantity    原始购买份数
         */
        public Item(Long itemId, Long productId, String productName, Integer quantity) {
            this(itemId, productId, productName, quantity, null);
        }
    }
}
