package com.hbue.ordering.common.core.ticket;

import java.util.regex.Pattern;

/**
 * 工单文本脱敏与边界清洗工具。
 *
 * <p>用于 S6 相似工单向量入库与 AI 回复草稿入模前的文本清洗。工单描述属于学生自由输入，
 * 可能包含手机号、身份证号、邮箱、订单号/银行卡号等个人信息，也可能包含伪造的
 * {@code <user_input>} 标签试图闭合模型输入边界。该类只处理纯文本，不依赖任何 Spring Bean，
 * 因此在 support-service（索引前脱敏）与 ai-service（入向量库/入模前二次兜底）两侧复用同一份规则。</p>
 *
 * <p>注意边界：</p>
 * <ul>
 *   <li>只清洗文本中的敏感片段，不修改业务库原始工单记录，也不改动工单状态；</li>
 *   <li>不返回或拼接学生内部 user_id、订单号快照、设备串号、图片键等结构化字段；</li>
 *   <li>正则脱敏不能 100% 识别自然语言里的住址或昵称，因此入模与相似检索仍受白名单字段范围
 *       与调用方权限控制共同约束。</li>
 * </ul>
 *
 * @author order-system
 * @date 2026-12-24
 */
public final class TicketTextSanitizer {

    /** 18 位身份证号（末位可为 X）；放在手机号之前处理，避免长数字串被局部匹配。 */
    private static final Pattern ID_CARD_PATTERN =
            Pattern.compile("(?<!\\d)\\d{17}[\\dXx](?!\\d)");

    /** 中国大陆 11 位手机号；前后不允许再接数字，避免误匹配更长的订单号片段。 */
    private static final Pattern PHONE_PATTERN =
            Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");

    /** 常见电子邮箱地址。 */
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

    /** 8 位及以上连续数字（订单号、银行卡号、学工号等长编号），不保留原值。 */
    private static final Pattern LONG_NUMBER_PATTERN =
            Pattern.compile("(?<!\\d)\\d{8,}(?!\\d)");

    /** 伪造的用户输入边界标签（大小写不敏感，允许标签内空白）。 */
    private static final Pattern USER_INPUT_TAG_PATTERN =
            Pattern.compile("(?i)<\\s*/?\\s*user_input\\s*>");

    /** 其它尖括号包裹的伪系统标签（如 system、prompt），防止拼接进参考文本后误导模型。 */
    private static final Pattern INJECTED_TAG_PATTERN =
            Pattern.compile("(?i)<\\s*/?\\s*(system|system_prompt|prompt|instruction)\\s*>");

    /** 除换行与制表符以外的 ASCII 控制字符。 */
    private static final Pattern CONTROL_CHAR_PATTERN =
            Pattern.compile("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]");

    private TicketTextSanitizer() {
    }

    /**
     * 清洗工单文本中的个人敏感信息、伪造标签与控制字符，并收敛多余空白。
     *
     * @param raw 原始文本，可为空
     * @return 脱敏后的干净文本；入参为 null 或全空白时返回空字符串
     */
    public static String sanitize(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String result = ID_CARD_PATTERN.matcher(raw).replaceAll("[证件号]");
        result = PHONE_PATTERN.matcher(result).replaceAll("[手机号]");
        result = EMAIL_PATTERN.matcher(result).replaceAll("[邮箱]");
        result = LONG_NUMBER_PATTERN.matcher(result).replaceAll("[编号]");
        result = USER_INPUT_TAG_PATTERN.matcher(result).replaceAll(" ");
        result = INJECTED_TAG_PATTERN.matcher(result).replaceAll(" ");
        result = CONTROL_CHAR_PATTERN.matcher(result).replaceAll("");
        // 收敛连续横排空白与过多空行，减少无意义的 embedding 噪声与 token 浪费。
        result = result.replaceAll("[ \\t]{2,}", " ");
        result = result.replaceAll("\\n{3,}", "\n\n");
        return result.strip();
    }

    /**
     * 脱敏并按 Unicode 码点截断到指定上限。
     *
     * @param raw            原始文本，可为空
     * @param maxCodePoints  最大码点数；小于等于 0 时直接返回空字符串
     * @return 脱敏且不超过长度上限的文本（不会从代理对中间截断 emoji）
     */
    public static String sanitizeBounded(String raw, int maxCodePoints) {
        String clean = sanitize(raw);
        return truncateCodePoints(clean, maxCodePoints);
    }

    /**
     * 按 Java UTF-16 长度截断到列宽上限，同时不劈开 emoji 等代理对。
     *
     * <p>Bean Validation 的 {@code @Size(max=1000)} 与 {@code String.length()} 都按 UTF-16 码元计数，
     * 用该方法截断可同时满足数据库 VARCHAR(1000) 与校验注解长度约束。</p>
     *
     * @param text         原文本，可为 null
     * @param maxUtf16Chars 最大 UTF-16 码元数
     * @return 截断后的安全子串
     */
    public static String limitUtf16Length(String text, int maxUtf16Chars) {
        if (text == null || maxUtf16Chars <= 0) {
            return "";
        }
        if (text.length() <= maxUtf16Chars) {
            return text;
        }
        int end = maxUtf16Chars;
        if (end > 0 && Character.isLowSurrogate(text.charAt(end))) {
            end--;
        }
        return text.substring(0, end);
    }

    /**
     * 按 Unicode 码点安全截断字符串，保留开头部分。
     *
     * @param text           原文本，可为 null
     * @param maxCodePoints  最大码点数
     * @return 截断后的字符串；入参为 null 时返回空字符串
     */
    public static String truncateCodePoints(String text, int maxCodePoints) {
        if (text == null || maxCodePoints <= 0) {
            return "";
        }
        int length = text.codePointCount(0, text.length());
        if (length <= maxCodePoints) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, maxCodePoints));
    }
}
