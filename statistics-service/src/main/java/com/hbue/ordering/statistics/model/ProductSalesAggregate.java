package com.hbue.ordering.statistics.model;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 管理端菜品销量排行的聚合中间结果。
 *
 * <p>不是数据库实体，只承接排行查询与菜名查询的投影列：排行查询填充
 * {@code windowId}、{@code productId}、{@code paidQuantity}；菜名查询填充
 * {@code productName}。使用包装类型区分「未查询到」与真实零值。</p>
 *
 * @author order-system
 * @date 2026-12-29
 */
@Data
public class ProductSalesAggregate {

    /**
     * 所属档口 ID。
     */
    private Long windowId;

    /**
     * 菜品 ID 快照。
     */
    private Long productId;

    /**
     * 区间内菜品原始购买份数，退款不冲减。
     */
    private Long paidQuantity;

    /**
     * 区间内菜品明细行金额合计；仅按销售额排序的排行查询填充，历史缺失行金额的明细不计入。
     */
    private BigDecimal grossAmount;

    /**
     * 区间内最近一笔支付明细的菜名快照；仅菜名查询填充。
     */
    private String productName;
}
