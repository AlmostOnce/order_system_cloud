package com.hbue.ordering.ai.support;

import com.hbue.ordering.common.core.exception.BusinessException;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Prompt 模板变量白名单校验器。
 *
 * <p>在管理端新建或启用 Prompt 版本前扫描模板中的占位符（{@code {{name}}} 或
 * {@code {name}}），拒绝白名单之外的未知变量，避免运营误拼占位符、把未渲染的
 * 变量字面量直接发给模型，或误引入未授权的数据槽位。</p>
 *
 * <p>正则只匹配合法标识符形态（字母/下划线开头，后接字母/数字/下划线），避免把
 * 普通 JSON 示例或成对花括号中的中文说明误判为模板变量。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@Component
public class AiPromptTemplateValidator {

    /**
     * 已登记的模板变量白名单；后续接入画像摘要、知识上下文等槽位时在此显式登记。
     */
    private static final Set<String> ALLOWED_VARIABLES = Set.of(
            "scene",
            "user_input",
            // L2 用户画像摘要槽位：仅放服务端派生且过期的画像文本，不放订单明细。
            "profile",
            // S6 工单辅助槽位：类型中文名、白名单分类选项、已按操作者范围过滤的相似工单参考。
            "ticket_type_label",
            "category_options",
            "similar_tickets"
    );

    /**
     * 匹配 {@code {{var}}} 与 {@code {var}} 两种常见占位符写法。
     */
    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile(
            "\\{\\{\\s*([a-zA-Z_][a-zA-Z0-9_]*)\\s*}}|(?<!\\{)\\{\\s*([a-zA-Z_][a-zA-Z0-9_]*)\\s*}(?!})");

    /**
     * 校验 Prompt 正文中的模板变量是否全部位于白名单内。
     *
     * @param content Prompt 正文
     * @throws BusinessException 正文为空或包含未登记变量时抛出 400 业务异常
     */
    public void validate(String content) {
        if (content == null || content.isBlank()) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "Prompt 内容不能为空");
        }
        Set<String> unknown = new LinkedHashSet<>();
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(content);
        while (matcher.find()) {
            String variable = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            if (!ALLOWED_VARIABLES.contains(variable)) {
                unknown.add(variable);
            }
        }
        if (!unknown.isEmpty()) {
            throw new BusinessException(
                    AiErrorCode.INVALID_INPUT,
                    "Prompt 包含未登记的模板变量：" + String.join("、", unknown));
        }
    }

    /**
     * 返回只读的变量白名单，供管理端文档或校验测试核对。
     *
     * @return 允许使用的模板变量名集合
     */
    public Set<String> allowedVariables() {
        return ALLOWED_VARIABLES;
    }
}
