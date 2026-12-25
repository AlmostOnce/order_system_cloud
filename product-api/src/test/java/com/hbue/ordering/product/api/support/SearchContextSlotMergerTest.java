package com.hbue.ordering.product.api.support;

import com.hbue.ordering.product.api.dto.SearchContextTurn;
import com.hbue.ordering.product.api.dto.SearchIntent;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 多轮追问槽位合并器单元测试。
 *
 * <p>重点验证：历史价格/口味/关键词继承、本轮改口覆盖、同维度口味替换、明确否定移除、
 * 模糊/清空价格不继承旧边界、上下文轮数上限与向量改写句拼接。</p>
 */
class SearchContextSlotMergerTest {

    /**
     * 纯价格修饰追问「再便宜点」：继承上一轮 15 元上限与「鸡肉/不辣」，不被模型幻觉的 30 元带偏。
     */
    @Test
    void shouldInheritPriceAndKeywordsForModifierOnlyFollowUp() {
        List<SearchContextTurn> context = List.of(new SearchContextTurn("15块以内不辣的鸡肉",
                new SearchIntent(List.of("鸡肉", "不辣"), null, new BigDecimal("15"),
                        List.of("SPICE:NONE"), List.of(), null, null)));
        // 模型对「再便宜点」误输出了 maxPrice=30 与关键词「便宜点」。
        SearchIntent modelNow = new SearchIntent(List.of("便宜点"), null, new BigDecimal("30"),
                List.of(), List.of(), null, null);

        SearchIntent merged = SearchContextSlotMerger.merge(context, modelNow, "再便宜点");

        assertEquals(new BigDecimal("15.00"), merged.maxPrice());
        assertNull(merged.minPrice());
        assertEquals(List.of("SPICE:NONE"), merged.tasteTags());
        assertEquals(List.of("鸡肉", "不辣"), merged.keywords());
    }

    /**
     * 本轮改口「换成20块以内的」：覆盖价格上限，保留未提及的历史关键词。
     */
    @Test
    void shouldOverridePriceWhenExplicitNewUpperBound() {
        List<SearchContextTurn> context = List.of(new SearchContextTurn("15块以内不辣的鸡肉",
                new SearchIntent(List.of("鸡肉", "不辣"), null, new BigDecimal("15"),
                        List.of("SPICE:NONE"), List.of(), null, null)));
        SearchIntent now = new SearchIntent(List.of(), null, new BigDecimal("20"),
                List.of(), List.of(), null, null);

        SearchIntent merged = SearchContextSlotMerger.merge(context, now, "那20块以内的呢");

        assertEquals(new BigDecimal("20.00"), merged.maxPrice());
        assertTrue(merged.keywords().contains("鸡肉"));
    }

    /**
     * 同维度口味替换：历史「不辣 SPICE:NONE」，本轮「换成微辣」应替换为 SPICE:LIGHT，且清掉模型幻觉窗口号。
     */
    @Test
    void shouldReplaceSpiceDimensionAndIgnoreHallucinatedWindow() {
        List<SearchContextTurn> context = List.of(new SearchContextTurn("3号窗口不辣的鸡肉",
                new SearchIntent(List.of("鸡肉", "不辣"), null, new BigDecimal("15"),
                        List.of("SPICE:NONE"), List.of(), 3L, null)));
        SearchIntent now = new SearchIntent(List.of("微辣"), null, null,
                List.of("SPICE:LIGHT"), List.of(), 99L, null);

        SearchIntent merged = SearchContextSlotMerger.merge(context, now, "换成微辣的呢");

        assertEquals(List.of("SPICE:LIGHT"), merged.tasteTags());
        // 本轮未提窗口编号，继承历史 3 号窗口；模型幻觉的 99 号因不在原句中被丢弃。
        assertEquals(3L, merged.windowId());
        assertEquals(new BigDecimal("15.00"), merged.maxPrice());
    }

    /**
     * 明确否定与换菜：「不要鸡肉了，想吃鱼」移除历史「鸡肉」，关键词以「鱼」为主。
     */
    @Test
    void shouldDropNegatedKeywordAndPreferReplacement() {
        List<SearchContextTurn> context = List.of(new SearchContextTurn("15块以内的鸡肉",
                new SearchIntent(List.of("鸡肉"), null, new BigDecimal("15"),
                        List.of(), List.of(), null, null)));
        SearchIntent now = new SearchIntent(List.of("鱼"), null, null,
                List.of(), List.of(), null, null);

        SearchIntent merged = SearchContextSlotMerger.merge(context, now, "不要鸡肉了，换成鱼吧");

        assertEquals(List.of("鱼"), merged.keywords());
        assertEquals(new BigDecimal("15.00"), merged.maxPrice());
    }

    /**
     * 「不限价格」清空价格限制；窗口与分类「不限」同样清空继承值。
     */
    @Test
    void shouldClearConstraintsWhenExplicitlyCleared() {
        List<SearchContextTurn> context = List.of(new SearchContextTurn("3号窗口15块以内的面",
                new SearchIntent(List.of("面"), null, new BigDecimal("15"),
                        List.of(), List.of(), 3L, 8L)));

        SearchIntent merged = SearchContextSlotMerger.merge(context, SearchIntent.empty(),
                "不限价格，哪个窗口都行");

        assertNull(merged.minPrice());
        assertNull(merged.maxPrice());
        assertNull(merged.windowId());
        assertEquals(8L, merged.categoryId());
    }

    /**
     * 上下文最多保留最近 3 轮；向量改写句拼接历史与本轮原句且不超过 120 字。
     */
    @Test
    void shouldCapContextToThreeTurnsAndBuildRewrittenQuery() {
        List<SearchContextTurn> raw = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            raw.add(new SearchContextTurn("第" + i + "轮", SearchIntent.empty()));
        }
        List<SearchContextTurn> sanitized = SearchContextSlotMerger.sanitizeContext(raw);
        assertEquals(3, sanitized.size());
        assertEquals("第3轮", sanitized.get(0).query());

        String rewritten = SearchContextSlotMerger.rewriteQuery(
                List.of(new SearchContextTurn("15块以内不辣的鸡肉", SearchIntent.empty())), "换成鱼");
        assertEquals("15块以内不辣的鸡肉 换成鱼", rewritten);
        // 无上下文时不做改写拼接。
        assertEquals("换成鱼", SearchContextSlotMerger.rewriteQuery(List.of(), "换成鱼"));
    }

    /**
     * 窗口改口且原句给出新编号：历史 2 号窗口 + 本轮「窗口换成手工面馆吧，3号窗口」，
     * 即使模型仍沿用/幻觉出 2 号，也必须以原句明确编号 3 号为准，不继承旧窗口。
     */
    @Test
    void shouldUseExplicitNewWindowIdWhenSwitchingWindow() {
        List<SearchContextTurn> context = List.of(new SearchContextTurn("2号窗口的鸡肉",
                new SearchIntent(List.of("鸡肉"), null, null,
                        List.of(), List.of(), 2L, null)));
        // 模型沿用了历史窗口 2，未抽到原句里的 3 号窗口。
        SearchIntent modelNow = new SearchIntent(List.of(), null, null,
                List.of(), List.of(), 2L, null);

        SearchIntent merged = SearchContextSlotMerger.merge(context, modelNow,
                "窗口换成手工面馆吧，3号窗口");

        assertEquals(3L, merged.windowId());
    }

    /**
     * 窗口改口但原句没有可解析编号：历史 2 号窗口 + 本轮「窗口换成手工面馆吧」，
     * 不得继续继承 2 号，应清空为不限窗口；模型幻觉的编号同样被丢弃。
     */
    @Test
    void shouldDropInheritedWindowWhenSwitchingWithoutParsableId() {
        List<SearchContextTurn> context = List.of(new SearchContextTurn("2号窗口的鸡肉",
                new SearchIntent(List.of("鸡肉"), null, null,
                        List.of(), List.of(), 2L, null)));
        SearchIntent modelNow = new SearchIntent(List.of(), null, null,
                List.of(), List.of(), 2L, null);

        SearchIntent merged = SearchContextSlotMerger.merge(context, modelNow,
                "窗口换成手工面馆吧");

        assertNull(merged.windowId());
    }

    /**
     * 多编号改口：原句「从2号窗口换到3号窗口」取最后提到的目标窗口 3 号。
     */
    @Test
    void shouldTakeLastExplicitWindowIdWhenSwitchingFromOldToNew() {
        List<SearchContextTurn> context = List.of(new SearchContextTurn("2号窗口的鸡肉",
                new SearchIntent(List.of("鸡肉"), null, null,
                        List.of(), List.of(), 2L, null)));

        SearchIntent merged = SearchContextSlotMerger.merge(context, SearchIntent.empty(),
                "从2号窗口换到3号窗口");

        assertEquals(3L, merged.windowId());
    }

    /**
     * 分类改口：历史分类 8 + 本轮「分类换成面食」无编号，应清空分类而不是继承 8；
     * 原句「换成3号分类」则取 3。
     */
    @Test
    void shouldDropInheritedCategoryWhenSwitchingCategory() {
        List<SearchContextTurn> context = List.of(new SearchContextTurn("3号窗口面食",
                new SearchIntent(List.of("面"), null, null,
                        List.of(), List.of(), null, 8L)));
        SearchIntent modelNow = new SearchIntent(List.of("面"), null, null,
                List.of(), List.of(), null, 8L);

        SearchIntent switchedWithoutId = SearchContextSlotMerger.merge(context, modelNow,
                "分类换成面食");
        assertNull(switchedWithoutId.categoryId());

        SearchIntent switchedWithId = SearchContextSlotMerger.merge(context, SearchIntent.empty(),
                "换成3号分类");
        assertEquals(3L, switchedWithId.categoryId());
    }

    /**
     * 显式下限「10块以上」在模型漏抽 minPrice 时由正则补齐，且不继承旧的 maxPrice。
     */
    @Test
    void shouldFillExplicitLowerBoundAndDropOldUpperBound() {
        List<SearchContextTurn> context = List.of(new SearchContextTurn("15块以内",
                new SearchIntent(List.of(), null, new BigDecimal("15"),
                        List.of(), List.of(), null, null)));
        SearchIntent merged = SearchContextSlotMerger.merge(context,
                new SearchIntent(List.of(), null, null, List.of(), List.of(), null, null), "10块以上的套餐");

        assertEquals(new BigDecimal("10.00"), merged.minPrice());
        assertNull(merged.maxPrice());
    }
}
