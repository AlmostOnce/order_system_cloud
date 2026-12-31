package com.hbue.ordering.ai.support;

/**
 * 自由文本中的 JSON 对象提取器。
 *
 * <p>模型输出常常在 JSON 前后附带解释文字或 Markdown 代码块围栏，直接整体解析会失败。
 * 本类按括号配对扫描截取第一个完整 JSON 对象，跳过字符串字面量内部的括号，避免
 * 「{"a":"}"}」这类内容把配对关系带偏。</p>
 *
 * <p>解析失败一律返回 {@code null}，由调用方按「模型没有给出可用结构」处理：
 * 结构化判定的产物只用于提示用户，不影响主链路，因此不做修补、不做猜测。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
public final class AiJsonObjectExtractor {

    /**
     * 禁止实例化工具类。
     */
    private AiJsonObjectExtractor() {
    }

    /**
     * 从自由文本中截取第一个完整的 JSON 对象。
     *
     * @param text 模型原始输出，可为空
     * @return JSON 文本；找不到完整对象时返回 {@code null}
     */
    public static String extract(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        int start = text.indexOf('{');
        if (start < 0) {
            return null;
        }
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char current = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (current == '\\') {
                    escaped = true;
                } else if (current == '"') {
                    inString = false;
                }
                continue;
            }
            if (current == '"') {
                inString = true;
            } else if (current == '{') {
                depth++;
            } else if (current == '}') {
                depth--;
                if (depth == 0) {
                    return text.substring(start, i + 1);
                }
            }
        }
        return null;
    }
}
