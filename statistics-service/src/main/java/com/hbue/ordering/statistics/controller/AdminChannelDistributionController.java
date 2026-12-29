package com.hbue.ordering.statistics.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.statistics.service.AdminChannelDistributionService;
import com.hbue.ordering.statistics.vo.AdminChannelDistributionVO;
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
 * 管理端支付渠道分布接口。
 *
 * <p>按订单首次支付成功时的渠道编码聚合订单数、销售额、份数与销售额占比；数据范围、
 * 档口与食堂参数校验与经营报表一致，无渠道记录归入 UNKNOWN。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@RestController
@RequestMapping("/statistics/admin")
public class AdminChannelDistributionController {

    /**
     * 渠道分布业务服务。
     */
    private final AdminChannelDistributionService distributionService;

    /**
     * Controller 只负责 HTTP 参数与响应封装，范围校验与聚合口径归 Service。
     *
     * @param distributionService 渠道分布业务服务
     */
    public AdminChannelDistributionController(AdminChannelDistributionService distributionService) {
        this.distributionService = distributionService;
    }

    /**
     * 查询区间内的支付渠道分布。
     *
     * @param jwt          当前登录操作者 JWT
     * @param windowId     可选单个档口 ID；为空表示按操作者范围汇总
     * @param restaurantId 可选食堂 ID
     * @param from         区间起点，ISO 日期时间
     * @param to           区间终点（不含），ISO 日期时间
     * @return 各渠道聚合与合计
     */
    @PreAuthorize("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER','GENERAL_MANAGER')")
    @GetMapping("/channel-distribution")
    public ApiResponse<AdminChannelDistributionVO> channelDistribution(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "windowId", required = false) Long windowId,
            @RequestParam(name = "restaurantId", required = false) Long restaurantId,
            @RequestParam(name = "from")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(name = "to")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to
    ) {
        Long operatorId = Long.valueOf(jwt.getSubject());
        return ApiResponse.success(distributionService.distribution(operatorId, windowId, restaurantId, from, to));
    }
}
