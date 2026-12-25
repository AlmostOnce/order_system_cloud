package com.hbue.ordering.ai.support;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Prompt 模板占位符渲染器。
 *
 * <p>先调用 {@link AiPromptTemplateValidator} 校验模板中的所有占位符都在白名单内，
 * 再把 {@code {{name}}} 或 {@code {name}} 替换为调用方传入的值；未提供值的白名单变量替换为空串，
 * 避免把未渲染的 {@code {{...}}} 字面量发给模型。</p>
 *
 * <p>替换值一律经 {@link Matcher#quoteReplacement(String)} 转义，防止值中包含 {@code $}
 * 或反斜杠（例如参考回复里写价格）被当成正则分组引用而抛出异常或串改其它片段。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Component
public class AiPromptTemplateRenderer {

    /** 与 AiPromptTemplateValidator 保持一致的占位符正则。 */
    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile(
            "\\{\\{\\s*([a-zA-Z_][a-zA-Z0-9_]*)\\s*}}|(?<!\\{)\\{\\s*([a-zA-Z_][a-zA-Z0-9_]*)\\s*}(?!})");

    /** 变量白名单校验器。 */
    private final AiPromptTemplateValidator validator;

    /**
     * 创建渲染器。
     *
     * @param validator 模板变量白名单校验器
     */
    public AiPromptTemplateRenderer(AiPromptTemplateValidator validator) {
        this.validator = validator;
    }

    /**
     * 校验并渲染模板。
     *
     * @param content 模板正文
     * @param values  变量名到替换值的映射；可为 null，缺失变量按空串处理
     * @return 渲染后的文本（调用方仍需按场景决定如何叠加安全后缀与边界标签）
     */
    public String render(String content, Map<String, String> values) {
        validator.validate(content);
        Map<String, String> safeValues = values == null ? Map.of() : values;
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(content);
        StringBuilder result = new StringBuilder(content.length());
        while (matcher.find()) {
            String variable = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            String replacement = safeValues.get(variable);
            matcher.appendReplacement(result,
                    Matcher.quoteReplacement(replacement == null ? "" : replacement));
        }
        matcher.appendTail(result);
        return result.toString();
    }
}
