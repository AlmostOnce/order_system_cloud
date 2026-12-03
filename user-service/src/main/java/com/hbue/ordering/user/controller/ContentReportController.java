package com.hbue.ordering.user.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.Audited;
import com.hbue.ordering.user.dto.request.SubmitReportRequest;
import com.hbue.ordering.user.service.ContentReportService;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 学生端内容举报提交入口。
 *
 * <p>同一个用户对同一对象只能举报一次；每次有效举报都会写一行明细，
 * 并给每个启用系统管理员发一条站内信。举报不改变内容状态，处置权在管理端。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Validated
@RestController
@Tag(name = "内容举报")
@RequestMapping("/users/me/reports")
@PreAuthorize("isAuthenticated()")
public class ContentReportController {

    private final ContentReportService reportService;

    public ContentReportController(ContentReportService reportService) {
        this.reportService = reportService;
    }

    /**
     * 提交举报。
     *
     * @param jwt     当前登录用户
     * @param request 对象、类型与补充说明
     * @return 无数据的成功响应
     */
    @PostMapping
    @Audited(action = "CONTENT_REPORT_SUBMIT", targetType = "#request.targetType",
            targetId = "#request.targetId", snapshot = false)
    public ApiResponse<Void> submit(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody SubmitReportRequest request
    ) {
        reportService.submit(Long.valueOf(jwt.getSubject()), request);
        return ApiResponse.success(null);
    }
}
