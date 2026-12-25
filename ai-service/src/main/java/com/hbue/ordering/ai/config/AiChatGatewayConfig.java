package com.hbue.ordering.ai.config;

import com.hbue.ordering.ai.service.AiChatGateway;
import com.hbue.ordering.ai.service.AiCircuitBreaker;
import com.hbue.ordering.ai.service.AiInvocationLogService;
import com.hbue.ordering.ai.service.AiModelCatalog;
import com.hbue.ordering.ai.service.impl.AiChatGatewayImpl;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.ai.support.AiTransientFailureClassifier;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 对话模型降级链装配。
 *
 * <p>降级链由「主模型 + 可选备用模型」组成：主模型是 Spring AI 按
 * {@code spring.ai.model.chat} 自动装配的唯一 {@link ChatModel}，提供方与模型名由
 * {@link AiModelCatalog} 解析；备用模型只在 {@code ai.fallback.enabled=true} 且
 * 端点、密钥、模型名齐备时构建，未启用时链长为 1，行为与单模型直连一致。</p>
 *
 * <p><b>场景级思考跳</b>：当 {@code ai.thinking.enabled=true} 且端点、密钥、模型名齐备时，
 * 额外构建 DashScope 推理跳并传给网关，但只在该场景 {@code thinking_enabled=1} 时置于
 * 降级链首位，失败回落主/备模型；未开启思考的场景完全不触碰该端点，不产生思考延迟与成本。</p>
 *
 * <p><b>备用模型不作为 Spring Bean 暴露</b>：它只属于这条降级链，注册成
 * {@code ChatModel} Bean 会让会话压缩等处按类型注入时出现多个候选，反而破坏现有
 * 「唯一 ChatModel」的假设。这里在装配网关时直接构建并持有它。</p>
 *
 * <p><b>为什么手工构建 OpenAI 兼容模型</b>：Spring AI 的
 * {@code spring.ai.model.chat} 一次只装配一个提供方，主模型为 Ollama/DashScope 时，
 * OpenAI 提供方不会创建 Bean。备用端点统一按 OpenAI 兼容协议构建，只读取
 * {@code ai.fallback.*} 配置，不依赖 {@code spring.ai.openai.*}，避免主备两套配置
 * 互相覆盖。SDK 自身重试固定为 0：重试由网关统一控制，避免一次调用被放大成多次计费。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
@Configuration
public class AiChatGatewayConfig {

    /**
     * 创建对话模型调用网关。
     *
     * @param chatModelProvider      Spring AI 自动装配的对话模型提供者
     * @param modelCatalog           当前生效的提供方与模型名解析器
     * @param properties             AI 业务参数配置
     * @param circuitBreaker         按提供方计数的熔断器
     * @param failureClassifier      瞬时失败判定器
     * @param invocationLogService   调用审计写入服务
     * @param metrics                运行指标
     * @return 降级链网关
     * @throws IllegalStateException 找不到唯一主模型时抛出，启动即失败而不是等首次请求
     */
    @Bean
    public AiChatGateway aiChatGateway(ObjectProvider<ChatModel> chatModelProvider,
                                       AiModelCatalog modelCatalog,
                                       AiProperties properties,
                                       AiCircuitBreaker circuitBreaker,
                                       AiTransientFailureClassifier failureClassifier,
                                       AiInvocationLogService invocationLogService,
                                       AiMetrics metrics) {
        ChatModel primaryModel = chatModelProvider.getIfUnique();
        if (primaryModel == null) {
            // 多个 ChatModel 或一个都没有都属于装配错误：前者无法判断主模型，后者无法调用。
            // 启动失败比首次请求时才暴露成 503 更容易定位。
            throw new IllegalStateException("未找到唯一的 ChatModel，无法装配 AI 对话模型降级链");
        }
        List<AiChatGateway.Hop> hops = new ArrayList<>(2);
        hops.add(new AiChatGateway.Hop(modelCatalog.provider(), modelCatalog.model(), primaryModel));

        AiProperties.Fallback fallback = properties.getFallback();
        if (fallback.isEnabled()) {
            hops.add(new AiChatGateway.Hop(
                    fallback.getProviderName(), fallback.getModel(), buildFallbackModel(fallback)));
        }
        AiProperties.Thinking thinking = properties.getThinking();
        AiChatGateway.Hop thinkingHop = thinking != null && thinking.isEnabled()
                ? new AiChatGateway.Hop(thinking.getProviderName(), thinking.getModel(),
                        buildThinkingModel(thinking))
                : null;
        return new AiChatGatewayImpl(
                hops, thinkingHop, circuitBreaker, failureClassifier, invocationLogService, metrics, properties);
    }

    /**
     * 构建场景级思考（推理）模型。
     *
     * <p>同样走 OpenAI 兼容协议，并在请求体附带 {@code enable_thinking=true} 打开
     * DashScope 兼容端点的思考模式；思考 token 由 Spring AI 的 {@code Usage} 聚合，
     * 沿用现有配额、并发与审计链路。不作为 Spring Bean 暴露，原因同备用模型。</p>
     *
     * @param thinking 思考模型配置
     * @return 思考对话模型
     */
    private ChatModel buildThinkingModel(AiProperties.Thinking thinking) {
        OpenAiChatOptions options = OpenAiChatOptions.builder()
                .baseUrl(thinking.getBaseUrl())
                .apiKey(thinking.getApiKey())
                .model(thinking.getModel())
                .timeout(Duration.ofMillis(thinking.getTimeoutMs()))
                .maxRetries(0)
                .extraBody(Map.of("enable_thinking", true))
                .build();
        return OpenAiChatModel.builder()
                .options(options)
                .build();
    }

    /**
     * 构建 OpenAI 兼容协议的备用对话模型。
     *
     * <p>参数已由 {@link AiProperties#validate()} 在启动时校验，这里只做装配。超时使用
     * 备用端点自己的配置，不复用主模型的全局读超时；重试次数固定为 0，由网关决定是否
     * 重试与切换下一跳。</p>
     *
     * @param fallback 备用模型配置
     * @return 备用对话模型
     */
    private ChatModel buildFallbackModel(AiProperties.Fallback fallback) {
        OpenAiChatOptions options = OpenAiChatOptions.builder()
                .baseUrl(fallback.getBaseUrl())
                .apiKey(fallback.getApiKey())
                .model(fallback.getModel())
                .timeout(Duration.ofMillis(fallback.getTimeoutMs()))
                .maxRetries(0)
                .build();
        return OpenAiChatModel.builder()
                .options(options)
                .build();
    }
}
