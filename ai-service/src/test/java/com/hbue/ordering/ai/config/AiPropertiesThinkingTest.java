package com.hbue.ordering.ai.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 场景级思考模型配置校验单元测试。
 *
 * <p>验证默认关闭时无需密钥即可通过，开启时必须齐备端点、密钥、模型名且超时在合法
 * 区间内，避免非法配置放行到请求路径上才暴露成难以定位的故障。</p>
 *
 * @author order-system
 * @date 2026-12-25
 */
class AiPropertiesThinkingTest {

    @Test
    void shouldPassWhenThinkingDisabledByDefault() {
        assertDoesNotThrow(() -> new AiProperties().validate());
    }

    @Test
    void shouldRejectThinkingEnabledWithoutCredentials() {
        AiProperties properties = new AiProperties();
        properties.getThinking().setEnabled(true);
        assertThrows(IllegalArgumentException.class, properties::validate);
    }

    @Test
    void shouldPassWhenThinkingEnabledWithCompleteConfig() {
        AiProperties properties = new AiProperties();
        AiProperties.Thinking thinking = properties.getThinking();
        thinking.setEnabled(true);
        thinking.setApiKey("test-key");
        thinking.setModel("qwen-plus");
        assertDoesNotThrow(properties::validate);
    }

    @Test
    void shouldRejectThinkingTimeoutOutOfRange() {
        AiProperties properties = new AiProperties();
        AiProperties.Thinking thinking = properties.getThinking();
        thinking.setEnabled(true);
        thinking.setApiKey("test-key");
        thinking.setModel("qwen-plus");
        thinking.setTimeoutMs(500);
        assertThrows(IllegalArgumentException.class, properties::validate);
    }
}
