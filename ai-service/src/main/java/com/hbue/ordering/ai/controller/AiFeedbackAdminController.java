package com.hbue.ordering.ai.controller;

import com.hbue.ordering.ai.dto.AiFeedbackSummaryResponse;
import com.hbue.ordering.ai.service.AiFeedbackService;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.AuditCoverageExempt;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 反馈管理端汇总接口。
 *
 * <p>类级 {@link PreAuthorize} 限定 {@code SYSTEM_ADMIN}：反馈负面率与高频原因反映
 * 整体模型与 Prompt 质量，不向普通用户开放。只读聚合查询，显式豁免管理操作审计。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@RestController
@RequestMapping("/ai/admin/feedback")
@Tag(name = "AI 管理接口")
@PreAuthorize("hasRole('SYSTEM_ADMIN')")
public class AiFeedbackAdminController {

    /**
     * 反馈业务服务。
     */
    private final AiFeedbackService feedbackService;

    /**
     * 创建反馈管理端控制器。
     *
     * @param feedbackService 反馈业务服务
     */
    public AiFeedbackAdminController(AiFeedbackService feedbackService) {
        this.feedbackService = feedbackService;
    }

    /**
     * 查询指定时间窗内的反馈汇总与负面原因分布。
     *
     * @param days      统计天数（默认 7，范围 1~90）
     * @param sceneCode 可选场景编码筛选
     * @return 聚合汇总结果
     */
    @GetMapping("/summary")
    @AuditCoverageExempt("反馈汇总只读统计，不写入管理操作审计")
    public ApiResponse<AiFeedbackSummaryResponse> summary(
            @RequestParam(value = "days", required = false) Integer days,
            @RequestParam(value = "sceneCode", required = false) String sceneCode) {
        return ApiResponse.success(feedbackService.summarize(days, sceneCode));
    }
}
