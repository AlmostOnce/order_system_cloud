package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.dto.AiChatHistoryResponse;
import com.hbue.ordering.ai.dto.AiChatRequest;
import com.hbue.ordering.ai.dto.AiChatResponse;
import com.hbue.ordering.ai.service.AiChatEndpointService;
import com.hbue.ordering.ai.service.AiChatHistoryService;
import com.hbue.ordering.ai.service.AiChatService;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 对话请求适配服务。统一解析当前主体，普通与流式请求复用同一对话业务服务。
 * 流式连接的线程、事件发送和结束处理在此集中管理。
 */
@Service
public class AiChatEndpointServiceImpl implements AiChatEndpointService {
    /** 对话业务服务，负责模型、配额、会话及审计。 */
    private final AiChatService chatService;

    /** 对话历史清理服务，负责同步清理模型上下文与展示消息。 */
    private final AiChatHistoryService historyService;

    /** 注入对话业务服务与历史清理服务。 */
    public AiChatEndpointServiceImpl(AiChatService chatService, AiChatHistoryService historyService) {
        this.chatService = chatService;
        this.historyService = historyService;
    }

    /** 普通对话直接返回完整结果，异常由全局处理器转换。 */
    @Override
    public AiChatResponse chat(Jwt principal, AiChatRequest request) {
        return chatService.chat(userId(principal), request.getMessage(), request.getConversationId(),
                request.getScene(), "Bearer " + principal.getTokenValue());
    }

    /**
     * 流式对话先建立事件响应，再在独立虚拟线程执行。
     * 客户端收到 delta 后显示正文，收到 done 后才将本轮标记为完成。
     */
    @Override
    public SseEmitter stream(Jwt principal, AiChatRequest request) {
        long userId = userId(principal);
        SseEmitter emitter = new SseEmitter(130_000L);
        AtomicBoolean finished = new AtomicBoolean();
        Thread worker = Thread.ofVirtual().unstarted(() -> {
            try {
                var response = chatService.stream(userId, request.getMessage(), request.getConversationId(),
                        request.getScene(), "Bearer " + principal.getTokenValue(), text -> {
                            try {
                                emitter.send(SseEmitter.event().name("delta").data(Map.of("text", text),
                                        MediaType.APPLICATION_JSON));
                            } catch (IOException exception) {
                                // 连接断开时中止模型流，未结算预留由对话服务释放。
                                throw new UncheckedIOException(exception);
                            }
                        });
                emitter.send(SseEmitter.event().name("done").data(response, MediaType.APPLICATION_JSON));
                finished.set(true);
                emitter.complete();
            } catch (Exception exception) {
                finished.set(true);
                try {
                    emitter.send(SseEmitter.event().name("error").data(
                            Map.of("message", "对话未完成，请重试"), MediaType.APPLICATION_JSON));
                } catch (Exception ignored) {
                    // 连接已关闭时无需再次发送。
                }
                emitter.complete();
            }
        });
        // 超时或连接关闭时中断等待模型流的工作线程，避免继续生成。
        Runnable cancel = () -> { if (!finished.get()) worker.interrupt(); };
        emitter.onTimeout(cancel);
        emitter.onError(error -> cancel.run());
        emitter.onCompletion(cancel);
        worker.start();
        return emitter;
    }

    /** 读取当前用户在指定场景下的最近会话历史，身份只取自已验签 JWT。 */
    @Override
    public AiChatHistoryResponse history(Jwt principal, String scene) {
        return historyService.history(userId(principal), scene);
    }

    /** 清空当前用户的全部 AI 对话历史，身份只取自已验签 JWT。 */
    @Override
    public int clearHistory(Jwt principal) {
        return historyService.clearHistory(userId(principal));
    }

    /**
     * 从当前主体读取内部用户编号，解析失败按未登录处理。
     * @param principal 当前请求主体
     * @return 内部用户编号
     */
    private long userId(Jwt principal) {
        try {
            return Long.parseLong(principal.getSubject());
        } catch (RuntimeException exception) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "登录身份无效，请重新登录");
        }
    }
}
