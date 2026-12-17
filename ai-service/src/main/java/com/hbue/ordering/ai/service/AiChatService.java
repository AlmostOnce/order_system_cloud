package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.dto.AiChatResponse;

/**
 * AI 对话基础服务契约。
 *
 * <p>当前只承载智能点餐助手的单轮对话最小链路，后续业务场景（查询理解、推荐理由、
 * 评论摘要等）应各自新增明确的场景方法，而不是让调用方直接把任意 Prompt 和模型
 * 参数透传进来。这样场景开关、配额、审计与输入防护始终由服务端统一控制。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
public interface AiChatService {

    /**
     * 以当前登录用户身份执行一次助手单轮对话。
     *
     * @param userId  从已验证 JWT 解析出的内部用户编号，不接受请求体传入
     * @param message 用户消息原文；方法内部会做长度校验与脱敏
     * @return 模型回答与调用元数据
     */
    AiChatResponse chat(long userId, String message);
}
