package com.hbue.ordering.statistics.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.statistics.service.FavoriteRankingService;
import com.hbue.ordering.statistics.vo.FavoriteRankingVO;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 学生端菜品收藏榜查询接口。
 *
 * <p>仅允许 CUSTOMER 角色访问；响应只含聚合人数与菜品编号，不暴露任何用户标识。
 * 与销量榜并列挂在 {@code /statistics/rankings} 下，由独立 Controller 保持职责单一。</p>
 */
@RestController
@RequestMapping("/statistics/rankings")
public class FavoriteStatisticsController {

    /**
     * 收藏榜查询服务，负责参数校验、周期计算与聚合装配。
     */
    private final FavoriteRankingService ranking;

    /**
     * 注入收藏榜服务。
     *
     * @param ranking 收藏榜查询服务
     */
    public FavoriteStatisticsController(FavoriteRankingService ranking) {
        this.ranking = ranking;
    }

    /**
     * 查询菜品收藏榜。
     *
     * <p>period 缺省为 ALL 收藏总榜，MONTH 为当前自然月月榜，WEEK 为当前 ISO 自然周周榜；
     * limit 缺省 50，范围 1 至 100；非法取值返回 400。</p>
     *
     * @param limit  返回条数，默认 50
     * @param period 周期，默认 ALL
     * @return 收藏榜响应
     */
    @GetMapping("/favorites")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ApiResponse<FavoriteRankingVO> favorites(
            @RequestParam(name = "limit", defaultValue = "50") int limit,
            @RequestParam(name = "period", defaultValue = "ALL") String period) {
        return ApiResponse.success(ranking.listRanking(limit, period));
    }
}
