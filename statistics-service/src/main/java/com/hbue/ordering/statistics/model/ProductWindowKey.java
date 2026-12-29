package com.hbue.ordering.statistics.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 档口与菜品的联合主键参数。
 *
 * <p>菜品排行先按份数截取前 N 条，再用这批 {@code (windowId, productId)} 组合批量查询
 * 最新菜名，避免为了补菜名扫描整个区间的全部明细。使用可读写的实体类而不是 record，
 * 便于 MyBatis 通过标准 getter 读取 {@code #{pair.windowId}} 等属性。</p>
 *
 * @author order-system
 * @date 2026-12-29
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ProductWindowKey {

    /**
     * 档口 ID。
     */
    private Long windowId;

    /**
     * 菜品 ID。
     */
    private Long productId;
}
