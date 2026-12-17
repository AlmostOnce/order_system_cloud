package com.hbue.ordering.ai.client.dto;

/**
 * AI 对话投递请求（服务间契约）。
 *
 * <p>一次模型调用产生两条消息：用户提问与模型回答成对下发，保证会话内序号连续。
 * 两个消息标识由 AI 服务稳定生成，重复投递时保持不变，通知侧据此去重。</p>
 *
 * @param customerId       归属顾客内部编号
 * @param conversationUuid 会话公开标识，必须是通知侧已存在的 AI 会话
 * @param userMessageUuid  用户提问的消息标识，幂等键
 * @param messageUuid      模型回答的消息标识，幂等键
 * @param userMessage      用户提问正文（人视图）
 * @param assistantMessage 模型回答正文
 * @param aiScene          AI 场景编码
 * @param aiModel          产生回答的模型名
 * @param inputTokens      入模 token 数
 * @param outputTokens     产出 token 数
 * @param aiToolTrace      工具调用摘要，当前无工具调用时为空
 * @author order-system
 * @date 2026-12-17
 */
public record AiChatTurnPayload(
        long customerId,
        String conversationUuid,
        String userMessageUuid,
        String messageUuid,
        String userMessage,
        String assistantMessage,
        String aiScene,
        String aiModel,
        Integer inputTokens,
        Integer outputTokens,
        String aiToolTrace) {
}
