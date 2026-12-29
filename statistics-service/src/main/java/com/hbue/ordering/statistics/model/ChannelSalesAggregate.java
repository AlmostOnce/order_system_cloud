package com.hbue.ordering.statistics.model;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 管理端支付渠道分布的聚合中间结果。
 *
 * <p>不是数据库实体，只承接按渠道分组的投影列：金额查询填充 {@code orderCount} 与
 * {@code grossAmount}，份数查询填充 {@code paidQuantity}，由服务层按渠道编码合并后
 * 计算占比。使用包装类型区分「未查询到」与真实零值。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Data
public class ChannelSalesAggregate {

    /**
     * 支付渠道编码；历史无渠道记录归入 UNKNOWN。
     */
    private String channelCode;

    /**
     * 该渠道区间内已支付订单数。
     */
    private Long orderCount;

    /**
     * 该渠道区间内应付金额合计，退款不冲减。
     */
    private BigDecimal grossAmount;

    /**
     * 该渠道区间内菜品原始购买份数，退款不冲减。
     */
    private Long paidQuantity;
}
