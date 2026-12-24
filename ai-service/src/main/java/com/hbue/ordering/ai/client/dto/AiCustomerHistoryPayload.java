package com.hbue.ordering.ai.client.dto;

/**
 * 清空某用户展示侧 AI 对话历史的内部请求。
 *
 * <p>只携带用户内部编号，由 AI 服务在完成 ai_db 会话清理后调用通知服务使用；
 * 不携带会话标识，因为同一顾客在通知侧只保留一个 AI 会话。</p>
 *
 * @param customerId 归属顾客内部编号
 * @author order-system
 * @date 2026-12-24
 */
public record AiCustomerHistoryPayload(long customerId) {
}
