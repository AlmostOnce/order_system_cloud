package com.hbue.ordering.ai.dto;

/**
 * 会话历史条目。
 *
 * <p>这是记忆端口对外暴露的最小结构：只保留角色与正文，不暴露会话存储的表结构或
 * 事件细节。这样对话编排只依赖端口，未来更换会话实现（Spring AI Session 栈、通知侧
 * 聊天表或其它）时不需要改动业务代码。</p>
 *
 * <p>正文是「模型视图」：用户消息在写入前已完成输入边界包装，助手消息是模型原文。
 * 展示用的原文不放在这里，由展示通道单独保存。</p>
 *
 * @param role    角色：{@link #ROLE_USER} 或 {@link #ROLE_ASSISTANT}
 * @param content 正文
 * @author order-system
 * @date 2026-12-17
 */
public record AiMemoryMessage(String role, String content) {

    /**
     * 用户消息角色。
     */
    public static final String ROLE_USER = "USER";

    /**
     * 助手消息角色。
     */
    public static final String ROLE_ASSISTANT = "ASSISTANT";
}
