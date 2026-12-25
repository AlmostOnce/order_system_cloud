package com.hbue.ordering.ai.dto;

/**
 * 工单分类建议与回复草稿模型输出（仅建议，不会自动修改工单分类或发送给学生）。
 *
 * @param suggestedCategory 经白名单校验后的建议分类编码；模型给出非法编码时为空
 * @param draftReply        回复草稿正文（已限长，不超过 1000 字）；不为空
 * @param promptVersion     本次使用的 Prompt 版本号，供追溯
 * @param model             实际生效的模型名（降级后可能与默认主模型不同）
 * @param invocationId      模型调用审计记录主键，供反馈或排查关联
 * @author order-system
 * @date 2026-12-24
 */
public record AiTicketDraftResponse(
        String suggestedCategory,
        String draftReply,
        int promptVersion,
        String model,
        Long invocationId) {
}
