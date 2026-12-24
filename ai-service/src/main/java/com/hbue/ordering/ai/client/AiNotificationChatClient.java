package com.hbue.ordering.ai.client;

import com.hbue.ordering.ai.client.dto.AiChatTurnPayload;
import com.hbue.ordering.ai.client.dto.AiConversationPayload;
import com.hbue.ordering.ai.client.dto.AiCustomerHistoryPayload;
import com.hbue.ordering.common.response.ApiResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/**
 * 通知服务聊天内部接口客户端。
 *
 * <p>AI 服务完成模型调用后，把本轮对话异步投递给通知服务落库。服务之间用共享密钥
 * {@code X-Internal-Token} 保护，网关不路由 {@code /internal/**} 前缀。</p>
 *
 * <p>两次调用的顺序不能颠倒：先建会话拿到实际的展示会话标识，再写入消息。通知侧
 * 按「同一顾客只保留一个 AI 会话」的规则返回会话标识，该标识可能与请求的标识不同
 * （顾客此前已有 AI 会话时），因此写入消息时必须用返回的标识。</p>
 *
 * <p>调用失败不向上抛出业务异常：投递任务会捕获异常并按退避策略重试，AI 回答本身
 * 不受投递状态影响。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@FeignClient(name = "notification-service", contextId = "aiNotificationChatClient")
public interface AiNotificationChatClient {

    /**
     * 创建或获取该顾客的 AI 助手会话。
     *
     * @param internalToken 服务间共享密钥
     * @param request       归属顾客与期望的会话标识
     * @return 实际的会话公开标识
     */
    @PostMapping("/internal/chat/ai-conversation")
    ApiResponse<String> openAiConversation(@RequestHeader("X-Internal-Token") String internalToken,
                                            @RequestBody AiConversationPayload request);

    /**
     * 写入一轮 AI 对话。
     *
     * @param internalToken 服务间共享密钥
     * @param request       本轮内容与元数据
     * @return 处理结果
     */
    @PostMapping("/internal/chat/ai-turn")
    ApiResponse<Void> appendAiTurn(@RequestHeader("X-Internal-Token") String internalToken,
                                    @RequestBody AiChatTurnPayload request);

    /**
     * 清空某顾客在通知侧的 AI 会话与展示消息。
     *
     * @param internalToken 服务间共享密钥
     * @param request       归属顾客
     * @return 处理结果
     */
    @PostMapping("/internal/chat/ai-history/clear")
    ApiResponse<Void> clearAiHistory(@RequestHeader("X-Internal-Token") String internalToken,
                                      @RequestBody AiCustomerHistoryPayload request);
}
