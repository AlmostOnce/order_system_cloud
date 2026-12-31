package com.hbue.ordering.statistics.model;

import lombok.Data;

/**
 * 收藏榜聚合查询的中间行：菜品编号与去重收藏人数。
 *
 * <p>只用于统计服务内部装配响应，不含任何用户标识。</p>
 */
@Data
public class FavoriteRankingRow {
    /**
     * 菜品编号。
     */
    private Long productId;
    /**
     * 收藏人数：总榜为当前净收藏人数，月/周榜为当期新增收藏去重人数。
     */
    private Long favoriteCount;
}
