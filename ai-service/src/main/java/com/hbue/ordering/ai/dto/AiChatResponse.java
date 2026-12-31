package com.hbue.ordering.ai.dto;

import java.util.List;
/**
 * 助手单轮对话响应。
 *
 * <p>除回答正文外，返回场景、提供方、模型、Prompt 版本与 token 用量，便于前端或
 * 排查人员确认回答来自哪一次配置；这些字段不改变“AI 只给建议”的业务边界。</p>
 *
 * @param scene         场景编码
 * @param conversationId 对话标识，客户端在下一次提问时带回即可延续上下文；它同时是
 *                        展示侧消息与模型上下文的关联键，记忆不可用时依然返回
 * @param answer        模型回答正文
 * @param provider      模型提供方
 * @param model         实际模型名
 * @param promptVersion 使用的 Prompt 版本
 * @param inputTokens   输入 token 数
 * @param outputTokens  输出 token 数
 * @param totalTokens   合计 token 数
 * @param durationMs     模型调用耗时（毫秒）
 * @param invocationId   本次成功调用的审计主键，供前端提交赞/踩反馈；审计写入失败时为空
 * @param cards          实时回查后的菜品导航卡片，无命中时为空列表
 * @param memoryProposal 待用户确认的长期记忆提议，无提议时为 null；客户端据此渲染
 *                        「记住 / 忽略」交互，未确认前不代表任何已生效的记忆
 * @author order-system
 * @date 2026-12-17
 */
public record AiChatResponse(
        String scene,
        String conversationId,
        String answer,
        String provider,
        String model,
        int promptVersion,
        int inputTokens,
        int outputTokens,
        int totalTokens,
        long durationMs,
        Long invocationId,
        List<AiMenuCard> cards,
        AiMemoryProposalVO memoryProposal
) {
    /** 统一空值并复制列表，保证普通响应与流式结束事件使用相同契约。 */
    public AiChatResponse {
        cards = cards == null ? List.of() : List.copyOf(cards);
    }
}
