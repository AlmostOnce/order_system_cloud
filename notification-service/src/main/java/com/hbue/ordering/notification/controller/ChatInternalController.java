package com.hbue.ordering.notification.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import com.hbue.ordering.notification.dto.AiChatConversationRequest;
import com.hbue.ordering.notification.dto.AiChatTurnRequest;
import com.hbue.ordering.notification.dto.AiHistoryClearRequest;
import com.hbue.ordering.notification.service.ChatService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 聊天内部接口，供 AI 服务写入 AI 助手会话与消息。
 *
 * <p>仅允许服务之间通过共享密钥调用，网关不配置 {@code /internal/**} 路由；安全过滤链
 * 对该前缀匿名放行，由本控制器逐个校验 {@code X-Internal-Token}，校验失败统一返回
 * 401。</p>
 *
 * <p>模型上下文由 AI 服务自持（会话表在 ai_db），本服务只负责用户可见的消息、未读与
 * 推送，因此写入是异步投递触发的：AI 服务投递失败时消息排队重试，不影响模型回答
 * 已经返回。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@RestController
@RequestMapping("/internal/chat")
public class ChatInternalController {

    /**
     * 聊天业务接口。
     */
    private final ChatService chats;

    /**
     * 服务间共享密钥校验器。
     */
    private final InternalScopeTokenVerifier internalScopeTokenVerifier;

    /**
     * 创建聊天内部接口控制器。
     *
     * @param chats                    聊天业务接口
     * @param internalScopeTokenVerifier 服务间共享密钥校验器
     */
    public ChatInternalController(ChatService chats, InternalScopeTokenVerifier internalScopeTokenVerifier) {
        this.chats = chats;
        this.internalScopeTokenVerifier = internalScopeTokenVerifier;
    }

    /**
     * 创建或获取 AI 助手会话。
     *
     * @param internalToken 服务间共享密钥
     * @param request       归属顾客与期望的会话标识
     * @return 会话公开标识
     */
    @PostMapping("/ai-conversation")
    public ApiResponse<String> openAiConversation(
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken,
            @RequestBody AiChatConversationRequest request) {
        internalScopeTokenVerifier.verify(internalToken);
        return ApiResponse.success(chats.openAiConversation(request.customerId(), request.conversationUuid()));
    }

    /**
     * 写入一轮 AI 对话。
     *
     * @param internalToken 服务间共享密钥
     * @param request       本轮内容与元数据
     * @return 处理成功响应
     */
    @PostMapping("/ai-turn")
    public ApiResponse<Void> appendAiTurn(
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken,
            @RequestBody AiChatTurnRequest request) {
        internalScopeTokenVerifier.verify(internalToken);
        chats.appendAiTurn(request.customerId(), request);
        return ApiResponse.success(null);
    }

    /**
     * 清空某顾客在通知侧的 AI 展示会话与消息。
     *
     * <p>由 AI 服务在用户主动清空历史或留存清理时调用；重复调用幂等，不存在会话时直接成功。</p>
     *
     * @param internalToken 服务间共享密钥
     * @param request       归属顾客
     * @return 处理成功响应
     */
    @PostMapping("/ai-history/clear")
    public ApiResponse<Void> clearAiHistory(
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken,
            @RequestBody AiHistoryClearRequest request) {
        internalScopeTokenVerifier.verify(internalToken);
        chats.clearAiHistory(request.customerId());
        return ApiResponse.success(null);
    }
}
