package com.hbue.ordering.common.core.nickname;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 昵称规则工具单元测试（违规昵称处置方案 §3.2–§3.4、§3.1）。
 *
 * <p>锁定四条字符串口径：输入清洗删除全部空白与零宽字符（含 Java {@code \s}
 * 不覆盖的全角空格与不换行空格）、黑名单规范化先 NFKC 后删空白再小写、快照按
 * 码点截断不劈开代理对、处置名固定「违规昵称#16位小写hex」且每次生成都不同。
 * 这些口径是三条业务线（user-service 校验、comment-service 快照、聊天落库）
 * 共用的唯一实现，测错一处等于三个库一起漂移。</p>
 *
 * @author order-system
 * @date 2026-12-16
 */
class NicknameRulesTest {

    /** 处置名固定总长：前缀 4 字 + '#' + 16 位 hex = 21 码点（方案 §3.1）。 */
    private static final int TAGGED_NAME_LENGTH = 21;

    /**
     * 输入清洗：半角空格、制表、换行、全角空格、不换行空格、零宽字符与 BOM 全部删除。
     *
     * <p>全角空格 U+3000 与 U+00A0 是旧实现 {@code replaceAll("\\s+","")} 的绕过口，
     * 必须显式断言；零宽字符肉眼不可见但参与唯一索引，混进去会产生两个"相同"昵称。</p>
     */
    @Test
    void cleanRemovesAllWhitespaceAndInvisibleChars() {
        assertEquals("小明", NicknameRules.clean("小 明"));
        assertEquals("小明", NicknameRules.clean("小\t明\n"));
        assertEquals("小明", NicknameRules.clean("小\u3000明"));
        assertEquals("小明", NicknameRules.clean("小\u00A0明"));
        assertEquals("小明", NicknameRules.clean("小\u200B明"));
        assertEquals("小明", NicknameRules.clean("小\u200D明"));
        assertEquals("小明", NicknameRules.clean("\uFEFF小明\uFEFF"));
        assertEquals("小明", NicknameRules.clean("\r\n小明\f"));
    }

    /**
     * 输入清洗：非空白字符原样保留，不做任何改写；纯空白输入清洗后为空串
     * （调用方据此返回 400），null 同样按空串处理。
     */
    @Test
    void cleanKeepsNonWhitespaceAndCollapsesBlankInput() {
        assertEquals("小_明-1.😀", NicknameRules.clean("小_明-1.😀"));
        assertEquals("", NicknameRules.clean("   "));
        assertEquals("", NicknameRules.clean("\u3000\u00A0\u200B"));
        assertEquals("", NicknameRules.clean(null));
        assertEquals("", NicknameRules.clean(""));
    }

    /**
     * 黑名单规范化：NFKC 先归一（全角转半角）、再删空白、最后小写，
     * 三个变体与原词收敛到同一匹配键。
     *
     * <p>这是「包含匹配」生效的前提：词条按规范化值入库，
     * 输入也走同一函数，两侧口径不一致就等于黑名单失效。</p>
     */
    @Test
    void normalizeCollapsesVariantsToSameKey() {
        String expected = NicknameRules.normalize("代刷课加V");
        // 全角字母数字转半角。
        assertEquals(expected, NicknameRules.normalize("代刷课加Ｖ"));
        // 加半角/全角空格的变体。
        assertEquals(expected, NicknameRules.normalize("代 刷 课 加 V"));
        assertEquals(expected, NicknameRules.normalize("代\u3000刷\u3000课\u3000加\u3000Ｖ"));
        // 大小写不敏感：Java 匹配与 MySQL utf8mb4_unicode_ci 唯一键同口径。
        assertEquals(expected, NicknameRules.normalize("代刷课加v"));
        // 零宽字符同样被清除。
        assertEquals(expected, NicknameRules.normalize("代\u200B刷\u200B课\u200B加\u200BＶ"));
        // 全部转小写。
        assertEquals(NicknameRules.normalize("ABC"), NicknameRules.normalize("ａｂｃ"));
        assertEquals("", NicknameRules.normalize(null));
    }

    /**
     * 快照截断：128 码点以内原样返回；超过按码点截到 128，emoji 代理对不被劈开。
     */
    @Test
    void snapshotTruncatesByCodePointsAndKeepsSurrogatePairs() {
        StringBuilder normal = new StringBuilder();
        for (int i = 0; i < 128; i++) {
            normal.append("名");
        }
        assertEquals(normal.toString(), NicknameRules.snapshot(normal.toString()));

        // 129 个中文字符 → 截到 128。
        StringBuilder over = new StringBuilder(normal).append("名");
        assertEquals(normal.toString(), NicknameRules.snapshot(over.toString()));

        // 129 个 emoji（每个 1 码点、2 个 UTF-16 单元）→ 旧 substring 口径会在 64 处误截；
        // 新口径应保留 128 个完整 emoji，总数 128 且不以半个代理对结尾。
        StringBuilder emojis = new StringBuilder();
        for (int i = 0; i < 129; i++) {
            emojis.append("😀");
        }
        String snapped = NicknameRules.snapshot(emojis.toString());
        assertEquals(128, snapped.codePointCount(0, snapped.length()));
        assertEquals(256, snapped.length());
        assertFalse(Character.isHighSurrogate(snapped.charAt(snapped.length() - 1)));
    }

    /**
     * 处置标记形态识别：'#' + 16 位小写 hex 结尾即拦截；
     * 15 位、大写 hex 或无标记的昵称不误伤。
     */
    @Test
    void looksLikeTaggedNameDetectsOnlyExactSuffix() {
        assertTrue(NicknameRules.looksLikeTaggedName("违规昵称#a3f9c2e17b4d8065"));
        assertTrue(NicknameRules.looksLikeTaggedName("某某#a3f9c2e17b4d8065"));
        assertFalse(NicknameRules.looksLikeTaggedName("某某#a3f9c2e17b4d806"));
        assertFalse(NicknameRules.looksLikeTaggedName("某某#A3F9C2E17B4D8065"));
        assertFalse(NicknameRules.looksLikeTaggedName("普通昵称"));
        assertFalse(NicknameRules.looksLikeTaggedName(null));
    }

    /**
     * 处置名生成：固定前缀 + '#' + 16 位小写 hex，总长恒为 21 码点，
     * 与原昵称内容无关；两次生成结果不同（64 bit 随机空间下撞车概率可忽略）。
     */
    @Test
    void buildViolationNameProducesFixedFormWithoutOriginalName() {
        String name = NicknameRules.buildViolationName();
        assertTrue(name.startsWith("违规昵称#"), "处置名应以「违规昵称#」开头：" + name);
        assertEquals(TAGGED_NAME_LENGTH, name.codePointCount(0, name.length()));
        String hash = name.substring("违规昵称#".length());
        assertTrue(hash.matches("[0-9a-f]{16}"), "标记应为 16 位小写 hex：" + hash);
        assertTrue(NicknameRules.looksLikeTaggedName(name), "生成的处置名应命中标记识别");

        String another = NicknameRules.buildViolationName();
        assertNotEquals(name, another, "两次生成不应得到同一个标记");
        assertEquals(TAGGED_NAME_LENGTH, another.codePointCount(0, another.length()));
    }
}
