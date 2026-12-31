package com.hbue.ordering.statistics.service;

import com.hbue.ordering.statistics.vo.FavoriteRankingVO;

/**
 * 学生端菜品收藏榜查询服务。
 *
 * <p>周期与条数由服务端校验，周期区间按 Asia/Shanghai 与 ISO 自然周计算，不接受客户端指定任意起止日期。</p>
 */
public interface FavoriteRankingService {
    /**
     * 查询收藏榜。
     *
     * @param limit  返回条数，范围 1 至 100，默认 50
     * @param period 周期：ALL 收藏总榜、MONTH 收藏月榜、WEEK 收藏周榜，缺省为 ALL
     * @return 收藏榜响应，无收藏时返回真实空榜
     */
    FavoriteRankingVO listRanking(int limit, String period);
}
