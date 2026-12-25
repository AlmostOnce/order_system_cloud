package com.hbue.ordering.ai.dto;

import java.util.List;

/**
 * 助手单个场景的会话历史响应。
 *
 * <p>历史与模型上下文按「用户 + 场景」隔离：{@code conversationId} 是该场景最近一次
 * 会话的标识，前端进入助手页时带回即可继续同一会话；历史为空时返回空串与空列表。
 * 展示数据来自投递账本，与模型上下文同留存期（默认 7 天）。</p>
 *
 * @param conversationId 该场景最近一次会话标识，无历史时为空串
 * @param messages       按时间升序排列的消息列表（用户提问与 AI 回答交替出现）
 * @author order-system
 * @date 2026-12-25
 */
public record AiChatHistoryResponse(String conversationId, List<AiChatHistoryMessage> messages) {

    /** 统一空值并复制列表，保证空历史也返回不可变空列表。 */
    public AiChatHistoryResponse {
        conversationId = conversationId == null ? "" : conversationId;
        messages = messages == null ? List.of() : List.copyOf(messages);
    }
}
