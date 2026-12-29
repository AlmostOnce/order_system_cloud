package com.hbue.ordering.statistics.service;

import com.hbue.ordering.statistics.vo.AdminProductRankingVO;

import java.time.LocalDateTime;

/**
 * 管理端菜品销量排行业务接口。
 *
 * <p>只统计区间内已支付订单的菜品原始购买份数，退款不冲减，口径与学生端销量榜一致；
 * 与经营报表共用同一套数据范围解析与 fail-closed 规则。</p>
 *
 * @author order-system
 * @date 2026-12-29
 */
public interface AdminProductRankingService {

    /**
     * 查询区间内菜品销量排行。
     *
     * @param operatorId   当前登录操作者 ID
     * @param windowId     可选单个档口 ID；必须落在操作者范围内
     * @param restaurantId 可选食堂 ID；通过档口归属收窄范围
     * @param from         区间起点（含）
     * @param to           区间终点（不含）
     * @param limit        返回条数，1-100
     * @param sort         排序口径：quantity（默认，按份数）或 amount（按明细行金额合计）
     * @return 菜品销量排行
     */
    AdminProductRankingVO ranking(Long operatorId, Long windowId, Long restaurantId, LocalDateTime from,
                                  LocalDateTime to, int limit, String sort);
}
