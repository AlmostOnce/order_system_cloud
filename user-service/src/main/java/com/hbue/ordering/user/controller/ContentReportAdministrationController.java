package com.hbue.ordering.user.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.Audited;
import com.hbue.ordering.user.dto.request.ResolveReportRequest;
import com.hbue.ordering.user.service.ContentReportService;
import com.hbue.ordering.user.service.ReportOperatorScope;
import com.hbue.ordering.user.vo.ReportItemVO;
import com.hbue.ordering.user.vo.ReportSummaryVO;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 举报受理队列。
 *
 * <p>独立前缀 {@code /moderation/reports}，避免与 {@code /users/{userUuid}} 的路径参数混淆。
 * 列表按被举报次数倒序；状态更新按对象整体生效，不逐条改明细。</p>
 *
 * <p>受理角色按 2026-12-30 决策 D3 分层：系统管理员受理全部类型，
 * 总经理受理全平台的评论类举报，食堂经理只受理来源属于本餐厅的评论类举报；
 * 头像、昵称类举报仍只由系统管理员处置。角色只决定「能做什么」，
 * 可见范围由数据范围快照决定，两者必须同时成立。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Validated
@RestController
@Tag(name = "举报受理")
@RequestMapping("/moderation/reports")
@PreAuthorize("hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER','RESTAURANT_MANAGER')")
public class ContentReportAdministrationController {

    private final ContentReportService reportService;

    public ContentReportAdministrationController(ContentReportService reportService) {
        this.reportService = reportService;
    }

    /**
     * 查询举报队列。
     *
     * @param status     状态过滤，可空
     * @param targetType 对象类型过滤，可空
     * @return 按累计次数倒序的对象列表
     */
    @GetMapping
    public ApiResponse<List<ReportItemVO>> list(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "targetType", required = false) String targetType
    ) {
        return ApiResponse.success(reportService.list(status, targetType, operatorScope(jwt)));
    }

    /**
     * 队列概览：待受理、处理中、今日处置与累计条数。
     *
     * <p>页面页头与侧栏角标共用；计数按对象去重，与队列行数一致，
     * 不按举报明细条数计，避免出现"角标 12 但只有 5 行"。</p>
     *
     * @return 概览计数
     */
    @GetMapping("/summary")
    public ApiResponse<ReportSummaryVO> summary(@AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.success(reportService.summary(operatorScope(jwt)));
    }

    /**
     * 更新某对象的举报状态。
     *
     * @param jwt     当前管理员
     * @param request 对象与目标状态
     * @return 无数据的成功响应
     */
    @PatchMapping("/status")
    @Audited(action = "CONTENT_REPORT_RESOLVE", targetType = "#request.targetType",
            targetId = "#request.targetId", snapshot = false)
    public ApiResponse<Void> resolve(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody ResolveReportRequest request
    ) {
        reportService.resolve(request, operatorScope(jwt));
        return ApiResponse.success(null);
    }

    /**
     * 从已通过资源服务器校验的 JWT 读取操作者编号与角色。
     *
     * <p>角色声明放在 {@code roles} 声明里，与权限映射器读取的声明名一致；
     * 数据范围不在这里解析，由服务层按受理时现查的范围快照判定。</p>
     *
     * @param jwt 当前操作者 JWT
     * @return 操作者身份
     */
    private ReportOperatorScope operatorScope(Jwt jwt) {
        return ReportOperatorScope.of(
                Long.valueOf(jwt.getSubject()),
                jwt.getClaimAsStringList("roles")
        );
    }
}
