package com.hbue.ordering.product.api.support;

import com.hbue.ordering.product.api.dto.SearchIntent;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 检索意图的归一化与校验器。
 *
 * <p>模型输出与缓存值都属于不可信输入：可能包含词表外的标签、颠倒的价格区间、
 * 超长关键词或越界编号。这里把所有字段收敛到受控范围内，<b>非法值静默丢弃</b>而不是
 * 让整个搜索失败——一个多余的口味标签不应该让用户搜不到菜。</p>
 *
 * <p>归一化规则与查询理解、索引写入共用 {@link TasteTagVocabulary}：标签编码两处一致，
 * 才能保证「模型说不辣 → 排除 SPICE:HOT」与「索引里确实存着 SPICE:HOT」能对上。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
public final class SearchIntentNormalizer {

    /**
     * 关键词数量上限。过多关键词会稀释 ES 相关性，也让模型输出难以约束。
     */
    private static final int MAX_KEYWORDS = 8;

    /**
     * 单个关键词长度上限（字符）。超过该长度基本是整句复制，不是检索关键词。
     */
    private static final int MAX_KEYWORD_LENGTH = 20;

    /**
     * 价格上限默认值（元）。超过该值的价格条件没有实际意义，按上限夹取。
     */
    public static final BigDecimal DEFAULT_MAX_PRICE = new BigDecimal("1000");

    /**
     * 工具类不允许实例化。
     */
    private SearchIntentNormalizer() {
    }

    /**
     * 按默认价格上限归一化意图。
     *
     * @param raw 模型输出或缓存中的原始意图，可为空
     * @return 归一化后的意图；入参为空时返回空意图
     */
    public static SearchIntent normalize(SearchIntent raw) {
        return normalize(raw, DEFAULT_MAX_PRICE);
    }

    /**
     * 归一化意图。
     *
     * <p>规则：</p>
     * <ul>
     *   <li>关键词去空白、丢弃空项与超长项、去重后最多保留 {@value #MAX_KEYWORDS} 个；</li>
     *   <li>价格必须非负并夹取到上限；下界大于上界视为无效区间，两端一并丢弃；</li>
     *   <li>口味标签只保留受控编码，词表外静默丢弃；</li>
     *   <li>同一标签同时出现在包含与排除中时以排除为准，从包含列表移除；</li>
     *   <li>窗口与分类编号必须为正整数，否则丢弃。</li>
     * </ul>
     *
     * @param raw          原始意图，可为空
     * @param priceCeiling 价格上限，可为空时使用默认值
     * @return 归一化后的意图，永不为 null
     */
    public static SearchIntent normalize(SearchIntent raw, BigDecimal priceCeiling) {
        if (raw == null) {
            return SearchIntent.empty();
        }
        BigDecimal ceiling = priceCeiling == null || priceCeiling.signum() <= 0
                ? DEFAULT_MAX_PRICE : priceCeiling;

        List<String> keywords = normalizeKeywords(raw.keywords());
        BigDecimal minPrice = normalizePrice(raw.minPrice(), ceiling);
        BigDecimal maxPrice = normalizePrice(raw.maxPrice(), ceiling);
        // 下界大于上界说明模型把区间读反了；与其猜测修正方向，不如整体丢弃这个区间，
        // 交给其它条件与关键词继续检索。
        if (minPrice != null && maxPrice != null && minPrice.compareTo(maxPrice) > 0) {
            minPrice = null;
            maxPrice = null;
        }

        Set<String> exclude = new LinkedHashSet<>();
        for (String tag : raw.excludeTasteTags()) {
            String canonical = TasteTagVocabulary.canonicalTag(tag);
            if (canonical != null) {
                exclude.add(canonical);
            }
        }
        Set<String> include = new LinkedHashSet<>();
        for (String tag : raw.tasteTags()) {
            String canonical = TasteTagVocabulary.canonicalTag(tag);
            // 排除优先：同一标签既被要求包含又被要求排除时不可能同时满足，按排除处理。
            if (canonical != null && !exclude.contains(canonical)) {
                include.add(canonical);
            }
        }

        return new SearchIntent(keywords, minPrice, maxPrice,
                new ArrayList<>(include), new ArrayList<>(exclude),
                normalizeId(raw.windowId()), normalizeId(raw.categoryId()));
    }

    /**
     * 归一化关键词列表：去空白、丢弃空项与超长项、去重并截断。
     *
     * @param keywords 原始关键词，可为空
     * @return 不可变关键词列表
     */
    private static List<String> normalizeKeywords(List<String> keywords) {
        if (keywords == null || keywords.isEmpty()) {
            return List.of();
        }
        Set<String> result = new LinkedHashSet<>();
        for (String keyword : keywords) {
            if (keyword == null) {
                continue;
            }
            String trimmed = keyword.trim();
            if (trimmed.isEmpty() || trimmed.length() > MAX_KEYWORD_LENGTH) {
                continue;
            }
            result.add(trimmed);
            if (result.size() >= MAX_KEYWORDS) {
                break;
            }
        }
        return List.copyOf(result);
    }

    /**
     * 归一化价格边界：负数丢弃，超出上限按上限夹取。
     *
     * @param price   原始价格，可为空
     * @param ceiling 价格上限
     * @return 合法价格；不可用时返回 null
     */
    private static BigDecimal normalizePrice(BigDecimal price, BigDecimal ceiling) {
        if (price == null || price.signum() < 0) {
            return null;
        }
        // 超过上限按上限夹取；夹取与普通取值统一保留两位小数，
        // 避免 15 与 15.00、1000 与 1000.00 在缓存与日志里表现成两个值。
        BigDecimal clamped = price.compareTo(ceiling) > 0 ? ceiling : price;
        return clamped.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    /**
     * 归一化编号类条件：必须为正整数。
     *
     * @param id 原始编号，可为空
     * @return 合法编号；不可用时返回 null
     */
    private static Long normalizeId(Long id) {
        return id == null || id <= 0 ? null : id;
    }
}
