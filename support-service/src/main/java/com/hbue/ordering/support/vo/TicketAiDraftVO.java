package com.hbue.ordering.support.vo;

import java.time.LocalDateTime;

/**
 * 管理端工单 AI 草稿视图。
 *
 * @param ticketId                公开工单 UUID
 * @param draftContent            草稿正文（仅供填入回复框，不会自动发送）
 * @param suggestedCategory       建议分类编码（已过白名单校验，可能为空串）
 * @param suggestedCategoryLabel  建议分类中文名（无有效建议时为空串）
 * @param status                  草稿状态：DRAFT / SENT
 * @param promptVersion           Prompt 版本号
 * @param modelName               实际生成模型名
 * @param createdAt               首次生成时间
 * @param updatedAt               最近生成时间
 * @param sentAt                  人工公开回复时间
 */
public record TicketAiDraftVO(
        String ticketId,
        String draftContent,
        String suggestedCategory,
        String suggestedCategoryLabel,
        String status,
        Integer promptVersion,
        String modelName,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        LocalDateTime sentAt) {
}
