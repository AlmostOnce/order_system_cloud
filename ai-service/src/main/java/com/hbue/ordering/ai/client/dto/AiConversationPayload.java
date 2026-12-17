package com.hbue.ordering.ai.client.dto;

/**
 * AI 助手会话创建请求（服务间契约）。
 *
 * <p>只承载通知侧建会话所需的两个字段：归属顾客与期望的会话标识。不传任何用户可
 * 写的内容，避免调用方伪造归属。</p>
 *
 * @param customerId       归属顾客内部编号
 * @param conversationUuid 期望的会话公开标识，由 AI 服务生成
 * @author order-system
 * @date 2026-12-17
 */
public record AiConversationPayload(long customerId, String conversationUuid) {
}
