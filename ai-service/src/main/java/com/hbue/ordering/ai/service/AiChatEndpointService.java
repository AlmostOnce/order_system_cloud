package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.dto.AiChatHistoryResponse;
import com.hbue.ordering.ai.dto.AiChatRequest;
import com.hbue.ordering.ai.dto.AiChatResponse;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 对话 HTTP 请求编排接口，负责将当前请求上下文交给对话服务并适配流式响应。
 */
public interface AiChatEndpointService {
    /**
     * 执行普通对话，业务失败交由统一异常处理器转换。
     *
     * @param principal 当前登录主体
     * @param request 对话请求
     * @return 完整回答
     */
    AiChatResponse chat(Jwt principal, AiChatRequest request);

    /**
     * 执行流式对话，逐段发送正文并在结束时发送完整响应。
     *
     * @param principal 当前登录主体
     * @param request 对话请求
     * @return SSE 事件流
     */
    SseEmitter stream(Jwt principal, AiChatRequest request);

    /**
     * 读取当前用户在指定场景下的最近会话历史。
     *
     * @param principal 当前登录主体
     * @param scene     场景编码，可为空
     * @return 会话标识与消息列表
     */
    AiChatHistoryResponse history(Jwt principal, String scene);

    /**
     * 清空当前用户的全部 AI 对话历史（模型上下文与展示消息，保留 L3 长期偏好）。
     *
     * @param principal 当前登录主体
     * @return 删除的模型上下文会话数量
     */
    int clearHistory(Jwt principal);
}
