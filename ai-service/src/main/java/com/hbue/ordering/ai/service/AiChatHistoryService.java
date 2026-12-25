package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.dto.AiChatHistoryResponse;

/**
 * AI 对话历史读取与清理服务。
 *
 * <p>读取：按「用户 + 场景」返回该场景最近一次会话的标识与展示消息，供助手页进入或
 * 切换场景时回填历史并续聊。展示数据来自投递账本，与模型上下文同留存期（默认 7 天）。</p>
 *
 * <p>清空：同时清理两侧对话数据：ai_db 中该用户的全部模型上下文会话与投递账本，
 * 以及通知侧该用户的 AI 展示会话与消息。两侧清理均幂等，失败时返回可重试错误。</p>
 *
 * <p>只清理对话历史，不清理 L3 长期偏好记忆；长期偏好由用户通过 {@code /ai/memory} 单独管理。</p>
 */
public interface AiChatHistoryService {

    /**
     * 读取当前用户在指定场景下的最近会话历史。
     *
     * @param userId    当前登录用户内部编号
     * @param sceneCode 场景编码，可为空；为空按 {@code assistant} 处理，未知或非学生场景拒绝
     * @return 会话标识与按时间升序排列的消息列表
     */
    AiChatHistoryResponse history(long userId, String sceneCode);

    /**
     * 清空当前用户的全部 AI 对话历史（保留用户已确认的长期偏好记忆）。
     *
     * @param userId 当前登录用户内部编号
     * @return 删除的模型上下文会话数量
     */
    int clearHistory(long userId);
}
