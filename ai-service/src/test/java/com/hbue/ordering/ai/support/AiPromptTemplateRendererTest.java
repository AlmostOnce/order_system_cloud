package com.hbue.ordering.ai.support;

import com.hbue.ordering.common.core.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Prompt 模板渲染器与扩展变量白名单测试。
 *
 * @author order-system
 * @date 2026-12-24
 */
class AiPromptTemplateRendererTest {

    private final AiPromptTemplateRenderer renderer =
            new AiPromptTemplateRenderer(new AiPromptTemplateValidator());

    /** 双花括号与单花括号变量都能渲染，JSON 示例花括号原样保留。 */
    @Test
    void shouldRenderKnownPlaceholdersAndKeepJsonBraces() {
        String out = renderer.render("类型：{{ticket_type_label}}，分类：{category_options}\n输出：{\"categoryCode\":\"OTHER\"}",
                Map.of("ticket_type_label", "用餐问题", "category_options", "- OTHER：其他"));
        assertEquals("类型：用餐问题，分类：- OTHER：其他\n输出：{\"categoryCode\":\"OTHER\"}", out);
    }

    /** 未提供的白名单变量替换为空串，不残留占位符字面量；画像与工单新变量均在白名单内。 */
    @Test
    void shouldReplaceMissingOptionalVariablesWithEmptyString() {
        String out = renderer.render("画像={{profile}}；参考={{similar_tickets}}；未填={scene}", Map.of("profile", "偏好清淡"));
        assertEquals("画像=偏好清淡；参考=；未填=", out);
        assertFalse(out.contains("{{"));
    }

    /** 替换值含 $ 或反斜杠时按字面量替换，不触发正则分组异常。 */
    @Test
    void shouldQuoteReplacementValuesContainingDollarSign() {
        String out = renderer.render("参考={{similar_tickets}}", Map.of("similar_tickets", "价格 $15 \\ 路径"));
        assertEquals("参考=价格 $15 \\ 路径", out);
    }

    /** 白名单之外的变量（如 api_key）仍然被拒绝。 */
    @Test
    void shouldStillRejectUnregisteredVariables() {
        assertThrows(BusinessException.class,
                () -> renderer.render("泄露 {{api_key}}", Map.of("api_key", "secret")));
    }
}
