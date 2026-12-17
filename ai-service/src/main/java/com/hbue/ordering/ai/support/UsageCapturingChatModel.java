package com.hbue.ordering.ai.support;

import com.hbue.ordering.ai.service.AiTokenUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

/**
 * 捕获 token 用量的对话模型装饰器。
 *
 * <p>会话压缩要生成摘要，而摘要由模型生成：这是一次真实但「内部」的模型调用，成本
 * 需要可归因。官方 {@code ChatModelSummarizer} 只返回摘要文本，不暴露这次调用的
 * token 用量，因此这里用装饰器包一层：调用原样透传给真实模型，响应原样返回，只把
 * 元数据里的用量记下来，供压缩完成后写审计。</p>
 *
 * <p>用量保存在线程局部变量里：压缩任务跑在专用单线程执行器上，线程局部变量既避免
 * 并发压缩互相覆盖读数，也不需要加锁。</p>
 *
 * <p>本类不作为 Spring Bean 暴露：它只是压缩链路内部的装饰器，若注册成
 * {@code ChatModel} Bean 会与自动装配的聊天模型产生歧义，反而影响对话客户端装配。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
public class UsageCapturingChatModel implements ChatModel {

    /**
     * 被装饰的真实对话模型。
     */
    private final ChatModel delegate;

    /**
     * 最近一次调用的 token 用量，按线程隔离。
     */
    private final ThreadLocal<AiTokenUsage> lastUsage = new ThreadLocal<>();

    /**
     * 创建装饰器。
     *
     * @param delegate 被装饰的真实对话模型
     */
    public UsageCapturingChatModel(ChatModel delegate) {
        this.delegate = delegate;
    }

    /**
     * 调用真实模型并记录用量。
     *
     * @param prompt 提示
     * @return 模型响应，与真实模型一致
     */
    @Override
    public ChatResponse call(Prompt prompt) {
        ChatResponse response = delegate.call(prompt);
        lastUsage.set(extractUsage(response));
        return response;
    }

    /**
     * 流式调用透传真实模型。本项目不使用流式，这里只保证接口完整。
     *
     * @param prompt 提示
     * @return 响应流
     */
    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return delegate.stream(prompt);
    }

    /**
     * 默认参数透传真实模型。
     *
     * @return 默认调用参数
     */
    @Override
    public ChatOptions getDefaultOptions() {
        return delegate.getDefaultOptions();
    }

    /**
     * 读取当前线程最近一次调用的 token 用量。
     *
     * @return token 用量；没有记录时为零值
     */
    public AiTokenUsage lastUsage() {
        AiTokenUsage usage = lastUsage.get();
        return usage == null ? AiTokenUsage.ZERO : usage;
    }

    /**
     * 清空当前线程记录的用量，避免上一次压缩的读数被误算到下一次。
     */
    public void clearUsage() {
        lastUsage.remove();
    }

    /**
     * 从响应元数据中提取 token 用量，并把空值、负值归零。
     *
     * @param response 模型响应
     * @return 规范化后的 token 用量
     */
    private AiTokenUsage extractUsage(ChatResponse response) {
        if (response == null || response.getMetadata() == null || response.getMetadata().getUsage() == null) {
            return AiTokenUsage.ZERO;
        }
        Usage usage = response.getMetadata().getUsage();
        int input = Math.max(usage.getPromptTokens(), 0);
        int output = Math.max(usage.getCompletionTokens(), 0);
        int total = Math.max(usage.getTotalTokens(), 0);
        // 部分提供方只填输入输出而把合计留空，这里至少按两者之和记账。
        total = Math.max(total, input + output);
        return new AiTokenUsage(input, output, total);
    }
}
