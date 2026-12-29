package com.hbue.ordering.statistics.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.statistics.service.AdminSalesReportService;
import com.hbue.ordering.statistics.vo.AdminOverviewVO;
import com.hbue.ordering.statistics.vo.AdminSalesReportVO;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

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
 * <p>本控制器同时提供轻量概览（供运营工作台首页）与 CSV 导出；三个端点共用同一套
 * 角色表达式、范围解析与聚合口径，导出仅返回聚合值，不含订单、用户或支付明细。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@RestController
@RequestMapping("/statistics/admin")
public class AdminSalesReportController {

    /**
     * 导出文件名中的时间格式：固定宽度，便于排序与排查。
     */
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm");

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
     * @return 经营报表，含分档口明细、分食堂汇总、趋势与对比基期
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

    /**
     * 查询运营工作台首页使用的轻量概览。
     *
     * <p>只返回标量、趋势、销售额最高的若干档口与环比标量；对比口径仅支持 PREVIOUS，
     * 不返回完整对比基期明细，减少首页请求的传输量与前端计算。</p>
     *
     * @param jwt          当前登录操作者 JWT
     * @param windowId     可选单个档口 ID；为空表示按操作者范围汇总
     * @param restaurantId 可选食堂 ID
     * @param bucket       趋势粒度 HOUR/DAY/WEEK/MONTH/YEAR，默认 DAY
     * @param compare      仅支持 PREVIOUS；为空表示不返回环比
     * @param topLimit     返回销售额最高的档口数，默认 8，范围 1-20
     * @param from         区间起点，ISO 日期时间
     * @param to           区间终点（不含），ISO 日期时间
     * @return 轻量概览
     */
    @PreAuthorize("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER','GENERAL_MANAGER')")
    @GetMapping("/overview")
    public ApiResponse<AdminOverviewVO> overview(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "windowId", required = false) Long windowId,
            @RequestParam(name = "restaurantId", required = false) Long restaurantId,
            @RequestParam(name = "bucket", required = false, defaultValue = "DAY") String bucket,
            @RequestParam(name = "compare", required = false) String compare,
            @RequestParam(name = "topLimit", required = false, defaultValue = "8") int topLimit,
            @RequestParam(name = "from")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(name = "to")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to
    ) {
        Long operatorId = Long.valueOf(jwt.getSubject());
        return ApiResponse.success(
                reportService.overview(operatorId, windowId, restaurantId, bucket, compare, from, to, topLimit));
    }

    /**
     * 导出经营报表 CSV。
     *
     * <p>参数与 {@code /sales-report} 完全一致，权限与数据范围同样由服务层复核。
     * 响应为带 UTF-8 BOM 的附件，文件名使用服务端区间时间生成，不拼接客户端原始输入；
     * 失败时仍由全局异常处理返回标准 JSON 错误，不会输出半截文件。</p>
     *
     * @param jwt          当前登录操作者 JWT
     * @param windowId     可选单个档口 ID
     * @param restaurantId 可选食堂 ID
     * @param bucket       趋势粒度 HOUR/DAY/WEEK/MONTH/YEAR，默认 DAY
     * @param compare      对比口径 PREVIOUS/YEAR/BOTH，默认不返回对比
     * @param from         区间起点，ISO 日期时间
     * @param to           区间终点（不含），ISO 日期时间
     * @return CSV 附件响应
     */
    @PreAuthorize("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER','GENERAL_MANAGER')")
    @GetMapping("/sales-report/export")
    public ResponseEntity<byte[]> exportSalesReport(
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
        byte[] csv = reportService.exportCsv(operatorId, windowId, restaurantId, bucket, compare, from, to);
        String filename = "sales-report-" + FILE_TIME.format(from) + "-" + FILE_TIME.format(to) + ".csv";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }
}
