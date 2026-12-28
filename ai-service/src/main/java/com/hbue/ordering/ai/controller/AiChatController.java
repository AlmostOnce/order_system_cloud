package com.hbue.ordering.ai.controller;

import com.hbue.ordering.ai.dto.AiChatHistoryResponse;
import com.hbue.ordering.ai.dto.AiChatRequest;
import com.hbue.ordering.ai.dto.AiChatResponse;
import com.hbue.ordering.ai.service.AiChatEndpointService;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.AuditCoverageExempt;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * AI 助手 HTTP 入口，接收经过校验的请求并返回普通响应或事件流。
 * 对话编排与流式连接处理由请求服务负责。
 * 对话接口只面向学生（CUSTOMER）开放，管理侧 AI 能力后续单独开设通道。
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
    @PreAuthorize("hasRole('CUSTOMER')")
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
    @PreAuthorize("hasRole('CUSTOMER')")
    @AuditCoverageExempt("流式调用沿用 AI 调用审计")
    public SseEmitter stream(@AuthenticationPrincipal Jwt principal, @Valid @RequestBody AiChatRequest request) {
        return chatEndpointService.stream(principal, request);
    }

    /**
     * 读取当前学生在指定场景下的最近会话历史，用于助手页进入或切换场景时回填并续聊。
     *
     * @param principal 当前登录主体
     * @param scene     场景编码，可为空（按默认点餐助手处理）
     * @return 会话标识与按时间升序排列的消息列表
     */
    @GetMapping("/chat/history")
    @PreAuthorize("hasRole('CUSTOMER')")
    @AuditCoverageExempt("AI 历史读取仅返回本人展示记录，不进入管理操作审计")
    public ApiResponse<AiChatHistoryResponse> history(@AuthenticationPrincipal Jwt principal,
                                                      // 必须显式写出 value = "scene"：IDEA 直接增量编译到 target/classes 时默认不带
                                                      // -parameters（字节码无 MethodParameters），省略 value 会导致 Spring 反射取不到参数名，
                                                      // 请求 /ai/chat/history 直接抛 IllegalArgumentException 返回 500。
                                                      @RequestParam(value = "scene", required = false) String scene) {
        return ApiResponse.success(chatEndpointService.history(principal, scene));
    }

    /**
     * 清空当前学生的全部 AI 对话历史：同时清理模型上下文会话与展示侧消息，保留已确认的长期偏好记忆。
     *
     * @param principal 当前登录主体
     * @return 删除的模型上下文会话数量
     */
    @DeleteMapping("/chat/history")
    @PreAuthorize("hasRole('CUSTOMER')")
    @AuditCoverageExempt("AI 对话历史清理由投递账本与调用日志承载，不进入管理操作审计")
    public ApiResponse<Integer> clearHistory(@AuthenticationPrincipal Jwt principal) {
        return ApiResponse.success(chatEndpointService.clearHistory(principal));
    }
}
