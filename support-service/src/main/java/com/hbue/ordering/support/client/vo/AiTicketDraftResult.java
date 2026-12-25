package com.hbue.ordering.support.client.vo;

/**
 * ai-service 返回的草稿与建议分类（仅建议，未落工单、未发学生）。
 *
 * @param suggestedCategory 经白名单校验的建议分类编码，可为空
 * @param draftReply        回复草稿正文
 * @param promptVersion     Prompt 版本号
 * @param model             实际生效模型名
 * @param invocationId      模型调用审计 ID
 */
public record AiTicketDraftResult(String suggestedCategory, String draftReply,
                                  Integer promptVersion, String model, Long invocationId) {
}
