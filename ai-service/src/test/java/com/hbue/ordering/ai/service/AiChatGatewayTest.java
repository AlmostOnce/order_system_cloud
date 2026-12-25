package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.service.impl.AiChatGatewayImpl;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.ai.support.AiTransientFailureClassifier;
import com.hbue.ordering.common.core.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 模型调用网关单元测试。
 *
 * <p>固定 P0-3 的四条核心约定：瞬时失败在同一跳内重试、确定性失败不重试、主模型
 * 耗尽后切换备用模型、熔断打开时跳过该跳；全部跳不可用时对外返回明确的降级错误码，
 * 并保证失败审计有落点。测试使用可控的 {@link ChatModel} 桩与熔断器桩，不连接真实
 * 模型、Redis 或数据库。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
class AiChatGatewayTest {

    /**
     * 网关配置：退避设为 0 让测试不等待，单跳最多尝试 2 次。
     */
    private AiProperties properties;

    /**
     * 熔断器桩，默认全部放行。
     */
    private AiCircuitBreaker circuitBreaker;

    /**
     * 审计写入桩。
     */
    private AiInvocationLogService invocationLogService;

    /**
     * 指标桩。
     */
    private AiMetrics metrics;

    /**
     * 真实的瞬时失败判定器，避免把判定逻辑也桩掉。
     */
    private AiTransientFailureClassifier failureClassifier;

    /**
     * 初始化测试依赖。
     */
    @BeforeEach
    void setUp() {
        properties = new AiProperties();
        properties.getResilience().setMaxAttemptsPerHop(2);
        properties.getResilience().setRetryBackoffMs(0);
        properties.getResilience().setTotalTimeoutMs(60000);
        circuitBreaker = mock(AiCircuitBreaker.class);
        when(circuitBreaker.allow(anyString())).thenReturn(AiCircuitBreaker.Decision.NORMAL);
        invocationLogService = mock(AiInvocationLogService.class);
        metrics = mock(AiMetrics.class);
        failureClassifier = new AiTransientFailureClassifier();
    }

    /**
     * 校验瞬时失败会在同一跳内重试，成功后返回主模型结果。
     */
    @Test
    void shouldRetryTransientFailureAndReturnPrimaryAnswer() {
        AtomicInteger attempts = new AtomicInteger();
        StubChatModel primary = new StubChatModel(prompt -> {
            if (attempts.getAndIncrement() == 0) {
                throw new TransientAiException("timeout");
            }
            return answer("主模型回答");
        });
        AiChatGateway gateway = gateway(primary, null);

        AiChatGateway.Result result = gateway.call(messages(), context());

        assertEquals("主模型回答", result.response().getResult().getOutput().getText());
        assertEquals("ollama", result.provider());
        assertEquals("qwen2.5:1.5b", result.model());
        assertEquals(2, primary.calls);
        verify(invocationLogService, times(1)).recordFailure(
                anyLong(), eq("assistant"), eq("ollama"), eq("qwen2.5:1.5b"),
                eq(3), eq(AiErrorCode.MODEL_UNAVAILABLE.code()), anyLong());
        verify(circuitBreaker, times(1)).recordFailure("ollama", false);
        verify(circuitBreaker, times(1)).recordSuccess("ollama");
        verify(metrics, times(1)).modelAttempt("ollama", "qwen2.5:1.5b", true, true);
    }

    /**
     * 校验主模型重试耗尽后切换备用模型，并返回备用模型的实际提供方。
     */
    @Test
    void shouldSwitchToFallbackAfterPrimaryExhausted() {
        StubChatModel primary = new StubChatModel(prompt -> {
            throw new TransientAiException("timeout");
        });
        StubChatModel fallback = new StubChatModel(prompt -> answer("备用模型回答"));
        AiChatGateway gateway = gateway(primary, fallback);

        AiChatGateway.Result result = gateway.call(messages(), context());

        assertEquals("备用模型回答", result.response().getResult().getOutput().getText());
        assertEquals("openai-compatible", result.provider());
        assertEquals("qwen-plus", result.model());
        assertEquals(2, primary.calls);
        assertEquals(1, fallback.calls);
        verify(invocationLogService, times(2)).recordFailure(
                anyLong(), eq("assistant"), eq("ollama"), eq("qwen2.5:1.5b"),
                eq(3), eq(AiErrorCode.MODEL_UNAVAILABLE.code()), anyLong());
        verify(circuitBreaker, times(1)).recordSuccess("openai-compatible");
    }

    /**
     * 校验确定性失败不重试，直接切换下一跳。
     */
    @Test
    void shouldNotRetryNonTransientFailure() {
        StubChatModel primary = new StubChatModel(prompt -> {
            throw new NonTransientAiException("bad request");
        });
        StubChatModel fallback = new StubChatModel(prompt -> answer("备用模型回答"));
        AiChatGateway gateway = gateway(primary, fallback);

        AiChatGateway.Result result = gateway.call(messages(), context());

        assertEquals("备用模型回答", result.response().getResult().getOutput().getText());
        assertEquals(1, primary.calls);
        assertEquals(1, fallback.calls);
        verify(invocationLogService, times(1)).recordFailure(
                anyLong(), eq("assistant"), eq("ollama"), eq("qwen2.5:1.5b"),
                eq(3), eq(AiErrorCode.MODEL_UNAVAILABLE.code()), anyLong());
    }

    /**
     * 校验全部跳失败时返回统一的降级错误码，且每次尝试都有失败审计。
     */
    @Test
    void shouldThrowDegradedWhenAllHopsFail() {
        StubChatModel primary = new StubChatModel(prompt -> {
            throw new TransientAiException("timeout");
        });
        StubChatModel fallback = new StubChatModel(prompt -> {
            throw new TransientAiException("timeout");
        });
        AiChatGateway gateway = gateway(primary, fallback);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> gateway.call(messages(), context()));

        assertEquals(AiErrorCode.MODEL_DEGRADED.code(), exception.getErrorCode().code());
        // 两个跳各尝试 2 次，每次失败都写一条审计。
        verify(invocationLogService, times(4)).recordFailure(
                anyLong(), eq("assistant"), anyString(), anyString(),
                eq(3), eq(AiErrorCode.MODEL_UNAVAILABLE.code()), anyLong());
    }

    /**
     * 校验熔断打开的跳在调用前被跳过，且不产生调用审计。
     */
    @Test
    void shouldSkipHopWhenCircuitOpen() {
        when(circuitBreaker.allow("ollama")).thenReturn(AiCircuitBreaker.Decision.DENY);
        StubChatModel primary = new StubChatModel(prompt -> answer("不应被调用"));
        StubChatModel fallback = new StubChatModel(prompt -> answer("备用模型回答"));
        AiChatGateway gateway = gateway(primary, fallback);

        AiChatGateway.Result result = gateway.call(messages(), context());

        assertEquals("备用模型回答", result.response().getResult().getOutput().getText());
        assertEquals(0, primary.calls);
        assertEquals(1, fallback.calls);
        verify(metrics, times(1)).circuitSkipped("ollama");
        verify(invocationLogService, never()).recordFailure(
                anyLong(), anyString(), eq("ollama"), anyString(),
                any(), anyString(), anyLong());
    }

    /**
     * 校验所有跳都在调用前被熔断跳过时，仍补一条降级失败审计。
     */
    @Test
    void shouldWriteDegradedAuditWhenAllHopsSkipped() {
        when(circuitBreaker.allow(anyString())).thenReturn(AiCircuitBreaker.Decision.DENY);
        StubChatModel primary = new StubChatModel(prompt -> answer("不应被调用"));
        StubChatModel fallback = new StubChatModel(prompt -> answer("不应被调用"));
        AiChatGateway gateway = gateway(primary, fallback);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> gateway.call(messages(), context()));

        assertEquals(AiErrorCode.MODEL_DEGRADED.code(), exception.getErrorCode().code());
        assertEquals(0, primary.calls);
        assertEquals(0, fallback.calls);
        verify(invocationLogService, times(1)).recordFailure(
                anyLong(), eq("assistant"), eq("ollama"), eq("qwen2.5:1.5b"),
                eq(3), eq(AiErrorCode.MODEL_DEGRADED.code()), anyLong());
    }

    /**
     * 校验场景级总超时覆盖值生效：首次尝试已超过覆盖预算后不再重试，也不再切换备用跳。
     */
    @Test
    void shouldApplySceneTimeoutOverrideFromContext() {
        StubChatModel primary = new StubChatModel(prompt -> {
            try {
                Thread.sleep(20);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            throw new TransientAiException("timeout");
        });
        StubChatModel fallback = new StubChatModel(prompt -> answer("备用模型回答"));
        AiChatGateway gateway = gateway(primary, fallback);
        // 全局预算 60000ms，场景覆盖 5ms：首次失败后已超预算，不应继续重试或切备用跳。
        AiChatGateway.CallContext context = new AiChatGateway.CallContext(7L, "assistant", 3, 5);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> gateway.call(messages(), context));

        assertEquals(AiErrorCode.MODEL_DEGRADED.code(), exception.getErrorCode().code());
        assertEquals(1, primary.calls);
        assertEquals(0, fallback.calls);
    }

    /**
     * 开启思考的场景优先走 DashScope 推理跳，成功时返回思考模型结果，主模型不被调用。
     */
    @Test
    void shouldUseThinkingHopFirstWhenSceneEnablesThinking() {
        StubChatModel thinking = new StubChatModel(prompt -> answer("思考模型回答"));
        StubChatModel primary = new StubChatModel(prompt -> answer("主模型回答"));
        AiChatGateway gateway = gatewayWithThinking(primary, null, thinking);

        AiChatGateway.Result result = gateway.call(messages(),
                new AiChatGateway.CallContext(7L, "assistant", 3, true));

        assertEquals("思考模型回答", result.response().getResult().getOutput().getText());
        assertEquals("dashscope-thinking", result.provider());
        assertEquals("qwen-plus", result.model());
        assertEquals(1, thinking.calls);
        assertEquals(0, primary.calls);
    }

    /**
     * 未开启思考的场景完全不触碰思考模型，即使已装配思考跳也走主模型。
     */
    @Test
    void shouldSkipThinkingHopWhenSceneDisablesThinking() {
        StubChatModel thinking = new StubChatModel(prompt -> answer("思考模型回答"));
        StubChatModel primary = new StubChatModel(prompt -> answer("主模型回答"));
        AiChatGateway gateway = gatewayWithThinking(primary, null, thinking);

        AiChatGateway.Result result = gateway.call(messages(), context());

        assertEquals("主模型回答", result.response().getResult().getOutput().getText());
        assertEquals("ollama", result.provider());
        assertEquals(0, thinking.calls);
        assertEquals(1, primary.calls);
    }

    /**
     * 思考跳确定性失败后回落到主模型，不阻断对话。
     */
    @Test
    void shouldFallbackToPrimaryWhenThinkingHopFails() {
        StubChatModel thinking = new StubChatModel(prompt -> {
            throw new NonTransientAiException("bad request");
        });
        StubChatModel primary = new StubChatModel(prompt -> answer("主模型回答"));
        AiChatGateway gateway = gatewayWithThinking(primary, null, thinking);

        AiChatGateway.Result result = gateway.call(messages(),
                new AiChatGateway.CallContext(7L, "assistant", 3, true));

        assertEquals("主模型回答", result.response().getResult().getOutput().getText());
        assertEquals("ollama", result.provider());
        assertEquals(1, thinking.calls);
        assertEquals(1, primary.calls);
    }

    /**
     * 未装配思考模型时，即使场景打开 thinking_enabled 也沿用主/备链，不产生云端推理调用。
     */
    @Test
    void shouldIgnoreThinkingFlagWhenNoThinkingHopConfigured() {
        StubChatModel primary = new StubChatModel(prompt -> answer("主模型回答"));
        AiChatGateway gateway = gateway(primary, null);

        AiChatGateway.Result result = gateway.call(messages(),
                new AiChatGateway.CallContext(7L, "assistant", 3, true));

        assertEquals("主模型回答", result.response().getResult().getOutput().getText());
        assertEquals("ollama", result.provider());
        assertEquals(1, primary.calls);
    }

    /**
     * 构造带可选思考跳的被测网关。
     *
     * @param primary  主模型桩
     * @param fallback 备用模型桩，可为空
     * @param thinking 思考模型桩，可为空
     * @return 网关实例
     */
    private AiChatGateway gatewayWithThinking(ChatModel primary, ChatModel fallback, ChatModel thinking) {
        List<AiChatGateway.Hop> hops = new ArrayList<>(2);
        hops.add(new AiChatGateway.Hop("ollama", "qwen2.5:1.5b", primary));
        if (fallback != null) {
            hops.add(new AiChatGateway.Hop("openai-compatible", "qwen-plus", fallback));
        }
        AiChatGateway.Hop thinkingHop = thinking == null ? null
                : new AiChatGateway.Hop("dashscope-thinking", "qwen-plus", thinking);
        return new AiChatGatewayImpl(hops, thinkingHop, circuitBreaker, failureClassifier,
                invocationLogService, metrics, properties);
    }

    /**
     * 构造被测网关。
     *
     * @param primary  主模型桩
     * @param fallback 备用模型桩，可为空表示未启用备用链
     * @return 网关实例
     */
    private AiChatGateway gateway(ChatModel primary, ChatModel fallback) {
        List<AiChatGateway.Hop> hops = new ArrayList<>(2);
        hops.add(new AiChatGateway.Hop("ollama", "qwen2.5:1.5b", primary));
        if (fallback != null) {
            hops.add(new AiChatGateway.Hop("openai-compatible", "qwen-plus", fallback));
        }
        return new AiChatGatewayImpl(hops, circuitBreaker, failureClassifier,
                invocationLogService, metrics, properties);
    }

    /**
     * 构造一次调用的审计上下文。
     *
     * @return 上下文
     */
    private AiChatGateway.CallContext context() {
        return new AiChatGateway.CallContext(7L, "assistant", 3);
    }

    /**
     * 构造本轮消息。
     *
     * @return 消息列表
     */
    private List<Message> messages() {
        return List.of(new UserMessage("你好"));
    }

    /**
     * 构造一个成功响应。
     *
     * @param text 回答文本
     * @return 模型响应
     */
    private ChatResponse answer(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    /**
     * 可控对话模型桩：按给定行为返回响应或抛异常，并记录调用次数。
     */
    private static final class StubChatModel implements ChatModel {

        /**
         * 每次调用的行为。
         */
        private final Function<Prompt, ChatResponse> behavior;

        /**
         * 调用次数。
         */
        private int calls;

        /**
         * 创建桩模型。
         *
         * @param behavior 调用行为
         */
        private StubChatModel(Function<Prompt, ChatResponse> behavior) {
            this.behavior = behavior;
        }

        /**
         * 执行桩行为。
         *
         * @param prompt 提示
         * @return 模型响应
         */
        @Override
        public ChatResponse call(Prompt prompt) {
            calls++;
            return behavior.apply(prompt);
        }
    }
}
