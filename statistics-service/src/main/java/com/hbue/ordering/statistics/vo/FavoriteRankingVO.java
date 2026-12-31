package com.hbue.ordering.statistics.vo;

import java.util.List;

/**
 * 学生端菜品收藏榜响应。
 *
 * <p>只包含聚合人数与菜品编号，不返回任何用户编号、用户哈希或收藏人信息。
 * 总榜为当前净收藏人数，月/周榜为当期新增收藏去重人数；已下架/不可点菜品由前端补全菜单后过滤并重排名次。</p>
 *
 * @param period    回显归一化后的周期代码：ALL / MONTH / WEEK
 * @param periodKey 周期键：ALL 为 ALLTIME，MONTH 为 YYYY-MM，WEEK 为 YYYY-Www
 * @param updatedAt 该期榜单对应的最新数据更新时间（UTC ISO 字符串，空榜取当前时间）
 * @param items     按收藏人数降序、菜品编号升序排列的榜单条目；无收藏时为空数组
 */
public record FavoriteRankingVO(String period, String periodKey, String updatedAt, List<Item> items) {
    /**
     * 收藏榜中的一条菜品记录。
     *
     * @param rank          服务端名次，从 1 连续编号（前端过滤不可点菜品后按展示顺序重排）
     * @param productId     菜品编号
     * @param favoriteCount 收藏人数：总榜为净人数，月/周为新增去重人数
     */
    public record Item(int rank, Long productId, long favoriteCount) {
    }
}
