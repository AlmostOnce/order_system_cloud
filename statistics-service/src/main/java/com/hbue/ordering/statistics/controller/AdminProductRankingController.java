package com.hbue.ordering.statistics.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.statistics.service.AdminProductRankingService;
import com.hbue.ordering.statistics.vo.AdminProductRankingVO;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

/**
 * 管理端菜品销量排行接口。
 *
 * <p>档口负责人、餐厅经理与总经理可访问；数据范围、档口与食堂参数校验由服务层统一解析，
 * 客户端不能借参数突破授权范围。排行只返回聚合份数，不包含订单、用户或支付明细。</p>
 *
 * @author order-system
 * @date 2026-12-29
 */
@RestController
@RequestMapping("/statistics/admin")
public class AdminProductRankingController {

    /**
     * 菜品排行业务服务。
     */
    private final AdminProductRankingService rankingService;

    /**
     * Controller 只负责 HTTP 参数与响应封装，范围校验与聚合口径归 Service。
     *
     * @param rankingService 菜品排行业务服务
     */
    public AdminProductRankingController(AdminProductRankingService rankingService) {
        this.rankingService = rankingService;
    }

    /**
     * 查询区间内菜品销量排行。
     *
     * @param jwt          当前登录操作者 JWT
     * @param windowId     可选单个档口 ID；为空表示按操作者范围汇总
     * @param restaurantId 可选食堂 ID
     * @param limit        返回条数，默认 20，范围 1-100
     * @param sort         排序口径：quantity（默认，按份数）或 amount（按明细行金额合计）
     * @param from         区间起点，ISO 日期时间
     * @param to           区间终点（不含），ISO 日期时间
     * @return 按请求排序口径排列的菜品排行
     */
    @PreAuthorize("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER','GENERAL_MANAGER')")
    @GetMapping("/product-ranking")
    public ApiResponse<AdminProductRankingVO> productRanking(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "windowId", required = false) Long windowId,
            @RequestParam(name = "restaurantId", required = false) Long restaurantId,
            @RequestParam(name = "limit", required = false, defaultValue = "20") int limit,
            @RequestParam(name = "sort", required = false, defaultValue = "quantity") String sort,
            @RequestParam(name = "from")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(name = "to")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to
    ) {
        Long operatorId = Long.valueOf(jwt.getSubject());
        return ApiResponse.success(rankingService.ranking(operatorId, windowId, restaurantId, from, to, limit, sort));
    }
}
