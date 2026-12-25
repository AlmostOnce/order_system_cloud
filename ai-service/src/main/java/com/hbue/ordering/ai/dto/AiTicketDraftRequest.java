package com.hbue.ordering.ai.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 工单分类建议与回复草稿生成请求（内部接口）。
 *
 * <p>{@code allowedCategories} 由 support-service 按工单类型从 SupportCategory 白名单传入，
 * ai-service 不自行维护工单分类枚举；返回的建议分类编码必须在传入白名单内，否则丢弃该建议。
 * {@code similarReferences} 必须是 support-service 已完成操作者数据范围过滤后的参考项。</p>
 *
 * @param operatorUserId    发起操作的处理人员工内部编号（用于配额、并发与审计归属）
 * @param ticketType        工单类型编码
 * @param currentCategory   工单当前分类编码（可空）
 * @param allowedCategories 该工单类型允许选择的分类编码与中文名白名单
 * @param problemText       当前工单脱敏后的问题描述与学生补充文本
 * @param similarReferences 已按操作者权限过滤的相似工单参考（分类名、脱敏问题、最近公开回复）
 * @author order-system
 * @date 2026-12-24
 */
public record AiTicketDraftRequest(
        @NotNull(message = "操作人编号不能为空")
        @Positive(message = "操作人编号必须为正数")
        Long operatorUserId,
        @NotBlank(message = "工单类型不能为空")
        @Size(max = 16, message = "工单类型最长 16 字符")
        String ticketType,
        @Size(max = 32, message = "当前分类编码最长 32 字符")
        String currentCategory,
        @NotEmpty(message = "允许分类白名单不能为空")
        @Size(max = 20, message = "允许分类数量过多")
        @Valid
        List<CategoryOption> allowedCategories,
        @NotBlank(message = "工单问题描述不能为空")
        @Size(max = 2000, message = "工单问题描述过长")
        String problemText,
        @Size(max = 10, message = "相似参考数量最多 10 条")
        @Valid
        List<SimilarReference> similarReferences) {

    /**
     * 分类白名单项。
     *
     * @param code  分类编码（SupportCategory.code）
     * @param label 分类中文名称（SupportCategory.label）
     */
    public record CategoryOption(
            @NotBlank(message = "分类编码不能为空")
            @Size(max = 32, message = "分类编码最长 32 字符")
            String code,
            @NotBlank(message = "分类名称不能为空")
            @Size(max = 64, message = "分类名称最长 64 字符")
            String label) {
    }

    /**
     * 相似工单参考片段。
     *
     * @param categoryLabel 相似工单分类中文名
     * @param problemText   脱敏问题摘要
     * @param staffReply    相似工单最近一条员工公开回复（可空，代表处理口径参考）
     */
    public record SimilarReference(
            @Size(max = 64, message = "分类名称过长")
            String categoryLabel,
            @NotBlank(message = "参考问题不能为空")
            @Size(max = 600, message = "参考问题过长")
            String problemText,
            @Size(max = 500, message = "参考回复过长")
            String staffReply) {
    }
}
