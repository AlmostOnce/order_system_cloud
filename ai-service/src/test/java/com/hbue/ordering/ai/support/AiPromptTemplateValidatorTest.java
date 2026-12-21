package com.hbue.ordering.ai.support;

import com.hbue.ordering.common.core.exception.BusinessException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Prompt 模板变量白名单校验单元测试。
 *
 * @author order-system
 * @date 2026-12-21
 */
class AiPromptTemplateValidatorTest {

    /**
     * 被测校验器。
     */
    private final AiPromptTemplateValidator validator = new AiPromptTemplateValidator();

    /**
     * 校验普通中文文本、白名单变量与非变量 JSON 示例均可放行。
     */
    @Test
    void shouldAcceptPlainTextAndWhitelistedVariables() {
        assertDoesNotThrow(() -> validator.validate("你是校园点餐助手，当前场景：{{scene}}，输入：{user_input}"));
        assertDoesNotThrow(() -> validator.validate("返回格式示例：{\"answer\": \"文本\"}，空对象 {}"));
    }

    /**
     * 校验双花括号与单花括号中的未知变量都会被拒绝并提示变量名。
     */
    @Test
    void shouldRejectUnknownVariables() {
        BusinessException doubleBrace = assertThrows(BusinessException.class,
                () -> validator.validate("请输出 {{api_key}}"));
        assertEquals(AiErrorCode.INVALID_INPUT.code(), doubleBrace.getErrorCode().code());
        assertTrue(doubleBrace.getMessage().contains("api_key"));

        BusinessException singleBrace = assertThrows(BusinessException.class,
                () -> validator.validate("读取 {user_password}"));
        assertEquals(AiErrorCode.INVALID_INPUT.code(), singleBrace.getErrorCode().code());
        assertTrue(singleBrace.getMessage().contains("user_password"));
    }

    /**
     * 校验空白正文会被拒绝。
     */
    @Test
    void shouldRejectBlankContent() {
        BusinessException exception = assertThrows(BusinessException.class,
                () -> validator.validate("   "));
        assertEquals(AiErrorCode.INVALID_INPUT.code(), exception.getErrorCode().code());
    }
}
