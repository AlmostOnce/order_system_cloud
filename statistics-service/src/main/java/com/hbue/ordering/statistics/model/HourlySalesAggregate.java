package com.hbue.ordering.statistics.model;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 管理端时段分布的聚合中间结果。
 *
 * <p>不是数据库实体，只承接按小时分组的投影列：金额查询填充 {@code orderCount} 与
 * {@code grossAmount}，份数查询填充 {@code paidQuantity}，由服务层按小时合并成 24 项
 * 完整序列。使用包装类型区分「未查询到」与真实零值。</p>
 *
 * @author order-system
 * @date 2026-12-29
 */
@Data
public class HourlySalesAggregate {

    /**
     * 支付时间所在小时（0-23，会话时区 UTC+8）。
     */
    private Integer hour;

    /**
     * 该小时已支付订单数。
     */
    private Long orderCount;

    /**
     * 该小时应付金额合计，退款不冲减。
     */
    private BigDecimal grossAmount;

    /**
     * 该小时菜品原始购买份数，退款不冲减。
     */
    private Long paidQuantity;
}
