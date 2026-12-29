package com.hbue.ordering.statistics.model;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 预聚合对账的按日聚合行。
 *
 * <p>不是数据库实体，只承接对账 SQL 的投影列：事实侧查询按日期填充订单数、金额、份数、
 * 退款金额与缺失行金额明细数；预聚合侧查询按周期键汇总对应维度。两侧结果在内存按
 * {@code dayKey} 对齐比较，任一指标不一致即视为对账差异并触发告警与重算。</p>
 *
 * <p>使用包装类型区分「查询未命中」与真实 0：某天没有任何事实或预聚合行时整行为 null，
 * 比较时按 0 处理。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Data
public class PreAggReconcileRow {

    /**
     * 自然日键，格式 YYYY-MM-DD（业务时区）。
     */
    private String dayKey;

    /**
     * 已支付订单数。
     */
    private Long orderCount;

    /**
     * 应付金额合计。
     */
    private BigDecimal grossAmount;

    /**
     * 原始购买份数。
     */
    private Long paidQuantity;

    /**
     * 完成退款的金额合计。
     */
    private BigDecimal refundAmount;

    /**
     * 缺少明细行金额的明细条数。
     */
    private Long missingAmountItems;
}
