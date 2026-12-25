package com.hbue.ordering.ai.dto;

import java.time.LocalDateTime;

/**
 * 助手历史消息条目：把投递账本里的一轮问答拆成前端可直接展示的两条气泡。
 *
 * <p>{@code role} 只取 {@code USER} 或 {@code AI}，前端据此区分左右气泡；
 * 正文为展示原文（用户提问在入账前已做手机号脱敏），不返回模型视图或工具调用细节。</p>
 *
 * @param messageUuid 消息公开标识，用作列表渲染键
 * @param role        消息角色：{@code USER} 用户提问、{@code AI} 模型回答
 * @param content     消息正文
 * @param createdAt   服务端 UTC+8 生成时间
 * @author order-system
 * @date 2026-12-25
 */
public record AiChatHistoryMessage(String messageUuid, String role, String content, LocalDateTime createdAt) {
}
