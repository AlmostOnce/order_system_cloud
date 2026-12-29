package com.hbue.ordering.statistics.model;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 经营统计趋势的聚合行。
 *
 * <p>只承接报表 Mapper 按时间粒度分组后的投影列：{@code period} 是数据库格式化后的
 * 时间标签（日、ISO 周或自然月），{@code orderCount} 与 {@code grossAmount} 是该粒度内
 * 已支付订单数与应付金额合计。金额与份数口径相同：首次支付归属，退款不冲减。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@Data
public class SalesTrendPointDO {

    /**
     * 时间粒度标签，由服务层白名单决定格式，不接受客户端任意格式。
     */
    private String period;

    /**
     * 该粒度内已支付订单数。
     */
    private Long orderCount;

    /**
     * 该粒度内应付金额合计。
     */
    private BigDecimal grossAmount;

    /**
     * 该粒度内菜品原始购买份数；仅份数趋势查询填充，金额趋势查询不读取此列。
     */
    private Long paidQuantity;
}
