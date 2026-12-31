package com.hbue.ordering.order.vo;

import com.hbue.ordering.order.model.OrderDO;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 订单服务提供给受信任内部调用方的最小订单视图。
 *
 * <p>与顾客侧 OrderDetailVO 不同，内部视图不含菜品快照等详情，
 * 且仅能通过共享密钥内部接口访问。该类型只暴露支付侧校验订单归属、金额和状态所需字段，
 * 不作为顾客接口响应。</p>
 *
 * @author order-system
 * @date 2026-10-12
 */
@Data
@Builder
public class OrderInternalVO {

    /**
     * 服务端毫秒时间戳；客户端仅用于显示，支付许可由服务端判定。
     */
    private Long paymentExpiresAt;
    private Long serverTime;

    /**
     * 订单 ID。
     */
    private Long orderId;

    /**
     * 订单号。
     */
    private String orderNo;

    /**
     * 订单所属档口 ID。
     *
     * <p>新增字段：支付服务的管理端只读查询需要据此按操作者的数据范围判断
     * 订单是否可见。仅做数据范围换算，不对外暴露。</p>
     */
    private Long windowId;

    /**
     * 下单用户 ID。
     */
    private Long userId;

    /**
     * 订单总金额。
     */
    private BigDecimal totalAmount;

    /**
     * 订单优惠总额，提供给可信支付调用方核对。
     */
    private BigDecimal discountAmount;

    /**
     * 订单应付金额；不得由支付服务用原价重新推算优惠。
     */
    private BigDecimal payableAmount;

    /**
     * 订单当前状态（数据库中文值）。
     */
    private String status;

    /**
     * 从订单持久化对象构建内部视图。
     *
     * @param orderDO 订单持久化对象
     * @return 内部订单视图
     */
    public static OrderInternalVO from(OrderDO orderDO) {
        return OrderInternalVO.builder()
                .orderId(orderDO.getOrderId())
                .paymentExpiresAt(com.hbue.ordering.order.util.OrderPaymentDeadline.epochMillis(orderDO))
                .serverTime(System.currentTimeMillis())
                .orderNo(orderDO.getOrderNo())
                .windowId(orderDO.getWindowId())
                .userId(orderDO.getUserId())
                .totalAmount(orderDO.getTotalAmount())
                .discountAmount(orderDO.getDiscountAmount() == null ? BigDecimal.ZERO : orderDO.getDiscountAmount())
                .payableAmount(orderDO.getPayableAmount() == null ? orderDO.getTotalAmount() : orderDO.getPayableAmount())
                .status(orderDO.getStatus())
                .build();
    }
}
