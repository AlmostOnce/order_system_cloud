package com.hbue.ordering.notification.dto;

/**
 * AI 助手会话创建请求。
 *
 * @param customerId       归属顾客内部编号
 * @param conversationUuid 期望的会话公开标识，由 AI 服务生成
 * @author order-system
 * @date 2026-12-17
 */
public record AiChatConversationRequest(long customerId, String conversationUuid) {
}
