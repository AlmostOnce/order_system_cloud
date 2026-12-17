package com.hbue.ordering.ai.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Spring AI 对话客户端装配。
 *
 * <p>只构建并复用一个无默认指令的 {@link ChatClient}：系统指令来自数据库里的
 * 版本化 Prompt，每次请求按场景解析，不在启动时固定。ChatClient 构建后不可变、
 * 可被多个请求线程并发使用；不要在请求中修改它的构建器状态。</p>
 *
 * <p>{@link ChatClient.Builder} 由 Spring AI 自动配置提供，其背后的 ChatModel 由
 * {@code spring.ai.model.chat} 选择的唯一提供方装配；本类不出现任何 Ollama、
 * DashScope 或 OpenAI 的具体类型，保证切换模型提供方只改配置。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Configuration
public class AiChatClientConfig {

    /**
     * 创建共享的 AI 对话客户端。
     *
     * @param builder Spring AI 自动配置的客户端构建器
     * @return 对话客户端
     */
    @Bean
    public ChatClient aiChatClient(ChatClient.Builder builder) {
        return builder.build();
    }
}
