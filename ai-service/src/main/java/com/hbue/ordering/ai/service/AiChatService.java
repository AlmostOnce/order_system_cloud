package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.dto.AiChatResponse;

/**
 * AI 对话基础服务契约。
 *
 * <p>当前承载智能点餐助手的对话链路：带会话上下文的对话，会话记忆由
 * {@link AiConversationMemory} 端口提供，实现可替换。后续业务场景（查询理解、推荐
 * 理由、评论摘要等）应各自新增明确的场景方法，而不是让调用方直接把任意 Prompt 和
 * 模型参数透传进来。这样场景开关、配额、审计与输入防护始终由服务端统一控制。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
public interface AiChatService {

    /**
     * 以当前登录用户身份执行一次助手对话。
     *
     * @param userId                从已验证 JWT 解析出的内部用户编号，不接受请求体传入
     * @param message               用户消息原文；方法内部会做长度校验与脱敏
     * @param conversationId        客户端携带的对话标识（36 位 UUID），可为空；为空时新建，
     *                              非空时复用并校验归属。它同时是会话标识与展示会话的关联键
     * @param sceneCode             场景编码，可为空；为空按 {@code assistant} 处理。只接受
     *                              已登记的场景，未知编码按输入错误拒绝，不静默回退
     * @return 模型回答与调用元数据
     */
    AiChatResponse chat(long userId, String message, String conversationId, String sceneCode);
}
