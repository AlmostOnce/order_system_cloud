package com.hbue.ordering.ai.service;

/**
 * 用户主动清空 AI 对话历史。
 *
 * <p>同时清理两侧对话数据：ai_db 中该用户的全部模型上下文会话与投递账本，
 * 以及通知侧该用户的 AI 展示会话与消息。两侧清理均幂等，失败时返回可重试错误。</p>
 *
 * <p>只清理对话历史，不清理 L3 长期偏好记忆；长期偏好由用户通过 {@code /ai/memory} 单独管理。</p>
 */
public interface AiChatHistoryService {

    /**
     * 清空当前用户的全部 AI 对话历史（保留用户已确认的长期偏好记忆）。
     *
     * @param userId 当前登录用户内部编号
     * @return 删除的模型上下文会话数量
     */
    int clearHistory(long userId);
}
