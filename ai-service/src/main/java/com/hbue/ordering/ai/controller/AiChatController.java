package com.hbue.ordering.ai.controller;

import com.hbue.ordering.ai.dto.AiChatRequest;
import com.hbue.ordering.ai.dto.AiChatResponse;
import com.hbue.ordering.ai.service.AiChatEndpointService;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.AuditCoverageExempt;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * AI 助手 HTTP 入口，接收经过校验的请求并返回普通响应或事件流。
 * 对话编排与流式连接处理由请求服务负责。
 */
@RestController
@RequestMapping("/ai")
@Tag(name = "AI 接口")
public class AiChatController {

    /** 对话请求处理服务。 */
    private final AiChatEndpointService chatEndpointService;

    /** 注入对话请求处理服务。 */
    public AiChatController(AiChatEndpointService chatEndpointService) {
        this.chatEndpointService = chatEndpointService;
    }

    /**
     * 执行普通对话。
     * @param principal 当前登录主体
     * @param request 用户消息、会话与场景
     * @return 完整回答及调用信息
     */
    @PostMapping("/chat")
    @AuditCoverageExempt("AI 调用由 ai_invocation_log 记录，不进入管理操作审计")
    public ApiResponse<AiChatResponse> chat(@AuthenticationPrincipal Jwt principal,
                                            @Valid @RequestBody AiChatRequest request) {
        return ApiResponse.success(chatEndpointService.chat(principal, request));
    }

    /**
     * 执行流式对话，发送 delta、done 或 error 事件。
     * @param principal 当前登录主体
     * @param request 与普通对话相同的请求
     * @return 持续输出的事件流
     */
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @AuditCoverageExempt("流式调用沿用 AI 调用审计")
    public SseEmitter stream(@AuthenticationPrincipal Jwt principal, @Valid @RequestBody AiChatRequest request) {
        return chatEndpointService.stream(principal, request);
    }
}
