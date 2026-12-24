package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.config.AiChatGatewayConfig;
import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.ai.support.AiTransientFailureClassifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 使用真实百炼备用模型验证网关切换。默认跳过，只有显式开启且提供本机密钥时才产生一次云端调用。
 * 主模型通过桩模拟失败，熔断与审计使用桩，避免修改共享环境的数据。
 */
@EnabledIfEnvironmentVariable(named = "AI_RUN_CLOUD_FALLBACK_CHECK", matches = "true")
class AiCloudFallbackIntegrationTest {

    /** 主模型失败后由现有网关装配并调用百炼，核对实际返回的模型与正文。 */
    @Test
    @SuppressWarnings("unchecked")
    void switchesToRealBailianModel() {
        String key = System.getenv("AI_FALLBACK_API_KEY");
        assertTrue(key != null && !key.isBlank(), "缺少百炼备用密钥");
        var properties = new AiProperties();
        var fallback = properties.getFallback();
        fallback.setEnabled(true);
        fallback.setProviderName("bailian");
        fallback.setBaseUrl("https://dashscope.aliyuncs.com/compatible-mode/v1");
        fallback.setApiKey(key);
        fallback.setModel("glm-5.4");
        fallback.setTimeoutMs(90000);
        properties.getResilience().setMaxAttemptsPerHop(1);
        properties.getResilience().setTotalTimeoutMs(120000);

        ChatModel primary = mock(ChatModel.class);
        when(primary.call(any(Prompt.class))).thenThrow(new NonTransientAiException("模拟主模型失败"));
        ObjectProvider<ChatModel> models = mock(ObjectProvider.class);
        when(models.getIfUnique()).thenReturn(primary);
        var catalog = mock(AiModelCatalog.class);
        when(catalog.provider()).thenReturn("local-test");
        when(catalog.model()).thenReturn("primary-test");
        var breaker = mock(AiCircuitBreaker.class);
        when(breaker.allow(anyString())).thenReturn(AiCircuitBreaker.Decision.NORMAL);
        var gateway = new AiChatGatewayConfig().aiChatGateway(models, catalog, properties, breaker,
                new AiTransientFailureClassifier(), mock(AiInvocationLogService.class), mock(AiMetrics.class));

        var result = gateway.call(List.of(new UserMessage("Reply with OK.")),
                new AiChatGateway.CallContext(1L, "assistant", 1));
        assertEquals("bailian", result.provider());
        assertEquals("glm-5.4", result.model());
        assertNotNull(result.response().getResult().getOutput());
        verify(primary, times(1)).call(any(Prompt.class));
        verify(breaker).recordSuccess("bailian");
    }
}
