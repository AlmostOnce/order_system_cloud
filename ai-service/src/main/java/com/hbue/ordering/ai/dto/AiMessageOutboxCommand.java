package com.hbue.ordering.ai.dto;

/**
 * 展示消息投递任务的入队命令。
 *
 * <p>由对话编排层在模型回答生成后构造，交给投递服务入队。这里只放「内容与元数据」，
 * 不放消息标识：标识由投递服务生成并保持稳定，是通知侧去重的依据。</p>
 *
 * @param conversationId   对话标识（AI 侧会话标识）
 * @param userId           会话归属用户内部编号
 * @param userMessage      用户提问正文（人视图，已脱敏）
 * @param assistantMessage 模型回答正文
 * @param scene            AI 场景编码
 * @param model            产生回答的模型名
 * @param inputTokens      入模 token 数
 * @param outputTokens     产出 token 数
 * @author order-system
 * @date 2026-12-17
 */
public record AiMessageOutboxCommand(
        String conversationId,
        long userId,
        String userMessage,
        String assistantMessage,
        String scene,
        String model,
        int inputTokens,
        int outputTokens) {
}
