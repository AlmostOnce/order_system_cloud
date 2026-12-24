package com.hbue.ordering.product.api.support;

import com.hbue.ordering.product.api.dto.SearchIntent;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 检索意图归一化单元测试。
 *
 * <p>覆盖词表外标签丢弃、排除优先、价格区间非法与超限、关键词去重与截断、编号非法
 * 丢弃五类规则。这些规则决定了模型输出能否被安全地转成检索条件。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
class SearchIntentNormalizerTest {

    /**
     * 词表外的口味标签被静默丢弃，词表内编码保留。
     */
    @Test
    void dropsUnknownTasteTags() {
        SearchIntent normalized = SearchIntentNormalizer.normalize(new SearchIntent(
                List.of(), null, null, List.of("FLAVOR:LIGHT", "NOT_A_TAG"), List.of(), null, null));

        assertEquals(List.of("FLAVOR:LIGHT"), normalized.tasteTags());
    }

    /**
     * 同一标签同时出现在包含与排除中时以排除为准。
     */
    @Test
    void exclusionWinsOverInclusion() {
        SearchIntent normalized = SearchIntentNormalizer.normalize(new SearchIntent(
                List.of(), null, null, List.of("SPICE:NONE"), List.of("SPICE:NONE"), null, null));

        assertTrue(normalized.tasteTags().isEmpty());
        assertEquals(List.of("SPICE:NONE"), normalized.excludeTasteTags());
    }

    /**
     * 下界大于上界时整段区间丢弃，不猜测修正方向。
     */
    @Test
    void dropsReversedPriceRange() {
        SearchIntent normalized = SearchIntentNormalizer.normalize(new SearchIntent(
                List.of(), new BigDecimal("30"), new BigDecimal("10"), List.of(), List.of(), null, null));

        assertNull(normalized.minPrice());
        assertNull(normalized.maxPrice());
    }

    /**
     * 负数价格被丢弃，超上限价格按上限夹取并保留两位小数。
     */
    @Test
    void clampsPriceToCeiling() {
        SearchIntent normalized = SearchIntentNormalizer.normalize(new SearchIntent(
                List.of(), new BigDecimal("-1"), new BigDecimal("5000"), List.of(), List.of(), null, null));

        assertNull(normalized.minPrice());
        assertEquals(new BigDecimal("1000.00"), normalized.maxPrice());
    }

    /**
     * 关键词去空白、去重并截断到上限，超长项被丢弃。
     */
    @Test
    void trimsDeduplicatesAndLimitsKeywords() {
        List<String> raw = new java.util.ArrayList<>(List.of(" 清淡 ", "清淡", "", "  "));
        for (int i = 0; i < 10; i++) {
            raw.add("关键词" + i);
        }
        raw.add("这是一个非常非常非常非常非常长的关键词超过二十个字符限制");

        SearchIntent normalized = SearchIntentNormalizer.normalize(new SearchIntent(
                raw, null, null, List.of(), List.of(), null, null));

        assertEquals(8, normalized.keywords().size());
        assertEquals("清淡", normalized.keywords().getFirst());
        assertTrue(normalized.keywords().stream().noneMatch(item -> item.length() > 20));
    }

    /**
     * 非正数的窗口与分类编号被丢弃。
     */
    @Test
    void dropsNonPositiveIds() {
        SearchIntent normalized = SearchIntentNormalizer.normalize(new SearchIntent(
                List.of(), null, null, List.of(), List.of(), 0L, -2L));

        assertNull(normalized.windowId());
        assertNull(normalized.categoryId());
    }

    /**
     * 空输入归一化为空意图，不抛异常。
     */
    @Test
    void returnsEmptyIntentForNullInput() {
        SearchIntent normalized = SearchIntentNormalizer.normalize(null);

        assertTrue(normalized.keywords().isEmpty());
        assertTrue(normalized.tasteTags().isEmpty());
        assertTrue(normalized.excludeTasteTags().isEmpty());
        assertNull(normalized.minPrice());
        assertNull(normalized.maxPrice());
    }
}
