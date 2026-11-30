package com.hbue.ordering.statistics.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.statistics.service.AdminSalesReportService;
import com.hbue.ordering.statistics.vo.AdminSalesReportVO;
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
 * 管理端经营报表与经营统计接口。
 *
 * <p>销售流水与营业额统计统一由统计服务负责；档口负责人、餐厅经理与总经理可访问。
 * 指定档口时校验该档口在操作者范围内，未指定时按操作者范围汇总。所有金额、订单数、
 * 份数、客单价与趋势均由服务端聚合后返回，前端只做展示与时间筛选。</p>
 *
 * <p>经营统计页会额外传入食堂 {@code restaurantId} 与趋势粒度 {@code bucket}；
 * 服务端通过档口归属把统计范围收窄到该食堂，客户端无法借此突破数据范围。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@RestController
@RequestMapping("/statistics/admin")
public class AdminSalesReportController {

    /**
     * 报表业务服务。
     */
    private final AdminSalesReportService reportService;

    /**
     * Controller 只负责 HTTP 参数与响应封装，聚合口径归 Service。
     *
     * @param reportService 报表业务服务
     */
    public AdminSalesReportController(AdminSalesReportService reportService) {
        this.reportService = reportService;
    }

    /**
     * 查询经营报表或经营统计。
     *
     * @param jwt          当前登录操作者 JWT
     * @param windowId     可选单个档口 ID；为空表示按操作者范围汇总
     * @param restaurantId 可选食堂 ID，经营统计页按食堂筛选时传入
     * @param bucket       趋势粒度 HOUR/DAY/WEEK/MONTH/YEAR，默认 DAY
     * @param compare      对比口径 PREVIOUS/YEAR/BOTH，默认不返回对比
     * @param from         区间起点，ISO 日期时间
     * @param to           区间终点（不含），ISO 日期时间
     * @return 经营报表，含分档口明细、趋势与对比基期
     */
    @PreAuthorize("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER','GENERAL_MANAGER')")
    @GetMapping("/sales-report")
    public ApiResponse<AdminSalesReportVO> salesReport(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "windowId", required = false) Long windowId,
            @RequestParam(name = "restaurantId", required = false) Long restaurantId,
            @RequestParam(name = "bucket", required = false, defaultValue = "DAY") String bucket,
            @RequestParam(name = "compare", required = false) String compare,
            @RequestParam(name = "from")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(name = "to")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to
    ) {
        Long operatorId = Long.valueOf(jwt.getSubject());
        return ApiResponse.success(
                reportService.summarize(operatorId, windowId, restaurantId, bucket, compare, from, to));
    }
}
