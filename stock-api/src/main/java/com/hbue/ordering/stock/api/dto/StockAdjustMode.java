package com.hbue.ordering.stock.api.dto;

/**
 * 管理端库存调整语义。
 *
 * <p>{@link #SET} 表示把可售数量直接设置为指定值（包括 0 售罄），
 * {@link #DELTA} 表示在当前可售数量上增减（正数补货、负数扣减）。
 * 两种语义都由库存服务在行锁内计算最终结果，调用方不得自行推算。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
public enum StockAdjustMode {

    /**
     * 设为指定可售数量。
     */
    SET,

    /**
     * 在当前可售数量上增减。
     */
    DELTA
}
