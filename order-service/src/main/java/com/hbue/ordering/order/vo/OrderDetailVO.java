package com.hbue.ordering.order.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.hbue.ordering.order.model.OrderDO;
import com.hbue.ordering.order.model.OrderItemDO;
import com.hbue.ordering.order.util.RefundRules;
import com.hbue.ordering.user.api.vo.UserBasicVO;
import lombok.Builder;
import lombok.Getter;
import lombok.ToString;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 面向顾客及商家接口的订单详情视图对象。
 *
 * <p>由订单 DO、可选的用户基础信息和订单明细快照组装，不暴露 MyBatis 持久化类型；
 * 列表摘要可以不加载 {@code items}，详情响应才包含下单时保存的商品快照。</p>
 *
 * @author order-system
 * @date 2026-09-28
 */
@Getter
@Builder(toBuilder = true)
@ToString
public class OrderDetailVO {

    /**
     * 服务端毫秒时间戳；客户端仅用于显示，支付许可由服务端判定。
     */
    private Long paymentExpiresAt;
    private Long serverTime;

    /**
     * 订单主键。
     */
    private Long orderId;

    /**
     * 订单编号。
     */
    private String orderNo;

    /**
     * 用户 ID。
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private Long userId;

    /**
     * 用户名。
     */
    private String username;

    /**
     * 窗口 ID。
     */
    private Long windowId;

    /**
     * 商品服务提供的店铺名称；历史订单也可展示停用店铺。
     */
    private String windowName;

    /**
     * 服务端计算的订单总金额。
     */
    private BigDecimal totalAmount;

    /**
     * 下单时保存的优惠券名称；无券订单为空。
     */
    private String couponTitle;

    /**
     * 订单优惠总额快照；旧订单或无券订单为零。
     */
    private BigDecimal discountAmount;

    /**
     * 用户实际应付金额；支付端以该快照为准。
     */
    private BigDecimal payableAmount;

    /**
     * 订单状态。
     */
    private String status;

    /**
     * 订单备注。
     */
    private String remark;

    /**
     * 取餐码。
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.ToString.Exclude
    private String pickupCode;

    /**
     * 订单创建时间。
     */
    private LocalDateTime createdAt;

    /**
     * 订单更新时间。
     */
    private LocalDateTime updatedAt;

    /**
     * 售后申请截止时刻（业务时区本地时间，与 createdAt 同口径）。
     *
     * <p>只有「已完成」订单有值；已支付、制作中、待取货尚未开始计时，不可申请的状态也没有截止时间。
     * 前端只用它展示"可在何时之前申请"，是否放行仍由 {@link #refundWindowClosed} 与服务端提交校验决定。</p>
     */
    private LocalDateTime refundableUntil;

    /**
     * 服务端判定的售后窗口是否已关闭。
     *
     * <p>前端据此隐藏或禁用申请表单，避免学生填完原因提交后才被告知超期。
     * 判定规则只保留在 {@code RefundRules} 一处，接口展示与提交校验共用同一份逻辑。</p>
     */
    private Boolean refundWindowClosed;

    /**
     * 下单时保存的菜品明细快照；列表摘要不查询此字段。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private List<OrderItemVO> items;

    /**
     * 从订单对象构造列表摘要。
     *
     * @param orderDO 订单持久化对象
     * @return 订单摘要视图
     * @throws NullPointerException {@code orderDO} 为 null 时抛出
     */
    public static OrderDetailVO from(OrderDO orderDO) {
        return from(orderDO, null, null);
    }

    /**
     * 从订单对象和明细快照构造详情视图。
     *
     * @param orderDO    订单持久化对象
     * @param orderItems 订单明细快照
     * @return 订单详情视图
     * @throws NullPointerException {@code orderDO} 为 null 时抛出
     */
    public static OrderDetailVO from(
            OrderDO orderDO,
            List<OrderItemDO> orderItems
    ) {
        return from(orderDO, null, orderItems);
    }

    /**
     * 从订单对象和用户信息构造订单视图。
     *
     * @param orderDO     订单持久化对象
     * @param userBasicVO 用户基础信息
     * @return 订单视图
     * @throws NullPointerException {@code orderDO} 为 null 时抛出
     */
    public static OrderDetailVO from(
            OrderDO orderDO,
            UserBasicVO userBasicVO
    ) {
        return from(orderDO, userBasicVO, null);
    }

    /**
     * 从订单、用户和明细数据构造完整详情视图。
     *
     * @param orderDO     订单持久化对象
     * @param userBasicVO 用户基础信息
     * @param orderItems  订单明细快照
     * @return 订单详情视图
     * @throws NullPointerException {@code orderDO} 为 null 时抛出
     */
    public static OrderDetailVO from(
            OrderDO orderDO,
            UserBasicVO userBasicVO,
            List<OrderItemDO> orderItems
    ) {
        OrderDO order = Objects.requireNonNull(orderDO, "orderDO must not be null");
        List<OrderItemVO> items = null;
        if (orderItems != null) {
            items = new ArrayList<>();
            for (OrderItemDO orderItem : orderItems) {
                items.add(OrderItemVO.from(orderItem));
            }
        }

        return OrderDetailVO.builder()
                .orderId(order.getOrderId())
                .paymentExpiresAt(com.hbue.ordering.order.util.OrderPaymentDeadline.epochMillis(order))
                .serverTime(System.currentTimeMillis())
                .orderNo(order.getOrderNo())
                .userId(order.getUserId())
                .username(userBasicVO == null ? null : userBasicVO.getUsername())
                .windowId(order.getWindowId())
                .totalAmount(order.getTotalAmount())
                .couponTitle(order.getCouponTitleSnapshot())
                .discountAmount(order.getDiscountAmount() == null ? BigDecimal.ZERO : order.getDiscountAmount())
                .payableAmount(order.getPayableAmount() == null ? order.getTotalAmount() : order.getPayableAmount())
                .status(order.getStatus())
                .remark(order.getRemark())
                .createdAt(order.getCreatedAt())
                .updatedAt(order.getUpdatedAt())
                // 售后时限与提交校验共用 RefundRules，now 取与提交路径相同的 JVM 本地时钟，
                // 避免展示口径与判定口径因时区不同而互相矛盾。
                .refundableUntil(RefundRules.refundableUntil(order.getStatus(), order.getCompletedAt()))
                .refundWindowClosed(RefundRules.isWindowClosed(order.getStatus(), order.getCompletedAt(), LocalDateTime.now()))
                .items(items)
                .build();
    }
}
