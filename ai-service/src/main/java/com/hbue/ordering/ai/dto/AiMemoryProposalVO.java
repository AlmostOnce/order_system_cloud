package com.hbue.ordering.ai.dto;

/**
 * 待用户确认的长期记忆提议。
 *
 * <p>只在助手判定「用户本轮明确表达了一个值得长期记住的偏好，且该偏好尚未出现在
 * 已保存的记忆中」时随对话响应下发，供客户端渲染「记住 / 忽略」交互。</p>
 *
 * <p><b>不是已生效的记忆</b>：本字段只是建议，服务端在真正写入前仍会再过一次长度与
 * 敏感内容校验，客户端不应据此改动任何本地偏好，也不应把它当作已保存的记忆展示。</p>
 *
 * @param content 提议记忆正文，一句话偏好描述；服务端已清洗、去控制字符并限长
 * @author order-system
 * @date 2026-12-30
 */
public record AiMemoryProposalVO(String content) {
}
