package com.hbue.ordering.order.vo;

import lombok.Builder;
import lombok.Getter;
import lombok.ToString;

import java.util.List;

/**
 * 取餐核销结果视图对象。
 *
 * <p>核销是交付动作，操作者必须当场知道「这一单该给什么」，因此成功响应直接带回订单号与
 * 菜品快照，不再要求前端为了看明细额外请求一次。明细与顾客侧订单详情同源，取的是下单时
 * 保存的菜名、规格与份数快照，不回查商品服务。</p>
 *
 * <p>该视图只服务商家侧核销，不包含学生姓名、手机号等下单人信息，也不包含取餐码明文。</p>
 *
 * @author order-system
 * @date 2026-12-07
 */
@Getter
@Builder
@ToString
public class PickupVerifyVO {

    /**
     * 已核销的订单 ID。
     */
    private Long orderId;

    /**
     * 订单编号，供交付时与学生核对。
     */
    private String orderNo;

    /**
     * 核销后的订单状态中文名称，固定为已完成。
     */
    private String status;

    /**
     * 本次应交付的总份数，按明细的可履约份数汇总，已退款份数不计入。
     */
    private Integer totalQuantity;

    /**
     * 订单菜品明细快照；历史脏数据没有明细时为空列表，不为 null。
     */
    private List<OrderItemVO> items;
}
