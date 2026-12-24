package com.hbue.ordering.product.api.support;

import com.hbue.ordering.product.api.dto.SearchIntent;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
     * 查询中「X到Y块/元」的价格区间表达式。
     */
    private static final Pattern PRICE_RANGE_PATTERN = Pattern.compile(
            "(?<![\\d.])(\\d+(?:\\.\\d+)?)\\s*(?:(?:到|至)\\s*|[-~]\\s*)(\\d+(?:\\.\\d+)?)\\s*(?:块钱|块|元)");

    /**
     * 查询中「15块以内」「20元以下」等后置上限表达。
     */
    private static final Pattern PRICE_UPPER_SUFFIX_PATTERN = Pattern.compile(
            "(?<![\\d.])(\\d+(?:\\.\\d+)?)\\s*(?:块钱|块|元)\\s*(?:以内|以下|之内|不到|不超过|不高于|封顶|最多|至多)");

    /**
     * 查询中「不超过20块」「最多15元」等前置上限表达。
     */
    private static final Pattern PRICE_UPPER_PREFIX_PATTERN = Pattern.compile(
            "(?:不超过|不高于|低于|小于|最多|至多|封顶)\\s*(\\d+(?:\\.\\d+)?)\\s*(?:块钱|块|元)?");

    /**
     * 查询中「20元左右」「20块上下」等模糊价格表达：模型容易把参考值误填成下限或上限，按原句确定性清空价格硬边界。
     */
    private static final Pattern PRICE_AROUND_PATTERN = Pattern.compile(
            "(?<![\\d.])\\d+(?:\\.\\d+)?\\s*(?:块钱|块|元)\\s*(?:左右|上下|附近)");

    /**
     * 窗口编号的上下文表达：「3号窗口」「3窗口」或「窗口编号3」「窗口: 3」，用于剔除模型编造或与价格数字混淆的编号。
     */
    private static final Pattern WINDOW_ID_CONTEXT_PATTERN = Pattern.compile(
            "([0-9]{1,9})\\s*号?\\s*窗口|窗口\\s*(?:编号|[Ii][Dd])?\\s*[:=：#]?\\s*([0-9]{1,9})");

    /**
     * 分类编号的上下文表达，与窗口编号同理。
     */
    private static final Pattern CATEGORY_ID_CONTEXT_PATTERN = Pattern.compile(
            "([0-9]{1,9})\\s*号?\\s*分类|分类\\s*(?:编号|[Ii][Dd])?\\s*[:=：#]?\\s*([0-9]{1,9})");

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
     * 先按共享规则归一化模型输出，再结合用户原始查询文本做确定性数值与编号校正。
     *
     * <p>本地 1.5B 小模型常见两类可复现偏差：把「15块以内」的数字误填到 minPrice、
     * 或在只说「2号窗口」时输出窗口 1。金额方向与编号是否真实出现在对应语境中属于确定性事实，
     * 用正则从用户原句复核比继续加提示词更可靠，且不增加任何模型调用耗时。</p>
     *
     * <p>边界：仅处理阿拉伯数字价格（中文数字如「十五块」仍沿用模型抽取结果）；区间匹配优先于上限匹配，
     * 上限匹配优先于「X元左右」清空规则；窗口与分类编号必须能在原句的「编号+窗口/分类」或反向语境中找到，
     * 否则丢弃该抽取编号（用户显式传入的查询参数不受此规则影响）。</p>
     *
     * @param raw       模型输出的原始意图，可为空
     * @param queryText 用户原始查询文本，可为空（为空时不做原句校正，直接返回常规归一化结果）
     * @return 归一化并校正后的意图，永不为 null
     */
    public static SearchIntent normalize(SearchIntent raw, String queryText) {
        SearchIntent base = normalize(raw);
        if (queryText == null || queryText.isBlank()) {
            return base;
        }

        BigDecimal minPrice = base.minPrice();
        BigDecimal maxPrice = base.maxPrice();

        Matcher rangeMatcher = PRICE_RANGE_PATTERN.matcher(queryText);
        Matcher upperSuffixMatcher = PRICE_UPPER_SUFFIX_PATTERN.matcher(queryText);
        Matcher upperPrefixMatcher = PRICE_UPPER_PREFIX_PATTERN.matcher(queryText);
        if (rangeMatcher.find()) {
            BigDecimal first = new BigDecimal(rangeMatcher.group(1));
            BigDecimal second = new BigDecimal(rangeMatcher.group(2));
            // 原句给出明确区间时以两个端点为准（min/max 由后续 normalize 比较收敛），避免模型只填一端。
            minPrice = first.min(second);
            maxPrice = first.max(second);
        } else if (upperSuffixMatcher.find()) {
            minPrice = null;
            maxPrice = new BigDecimal(upperSuffixMatcher.group(1));
        } else if (upperPrefixMatcher.find()) {
            minPrice = null;
            maxPrice = new BigDecimal(upperPrefixMatcher.group(1));
        } else if (PRICE_AROUND_PATTERN.matcher(queryText).find()) {
            // 「X元左右」没有硬边界，模型给出的猜测边界全部清空，交由相关性检索处理。
            minPrice = null;
            maxPrice = null;
        }

        Set<Long> windowIds = extractContextIds(WINDOW_ID_CONTEXT_PATTERN, queryText);
        Set<Long> categoryIds = extractContextIds(CATEGORY_ID_CONTEXT_PATTERN, queryText);
        Long windowId = base.windowId() != null && windowIds.contains(base.windowId()) ? base.windowId() : null;
        Long categoryId = base.categoryId() != null && categoryIds.contains(base.categoryId()) ? base.categoryId() : null;

        // 再走一次完整归一化，统一应用非负、上限夹取与两位小数规则。
        return normalize(new SearchIntent(base.keywords(), minPrice, maxPrice, base.tasteTags(),
                base.excludeTasteTags(), windowId, categoryId), DEFAULT_MAX_PRICE);
    }

    /**
     * 从编号语境正则中提取出现过的正整数编号集合。
     *
     * @param pattern   含最多两个捕获组的语境正则
     * @param queryText 用户原始查询
     * @return 原句中明确提到的编号集合
     */
    private static Set<Long> extractContextIds(Pattern pattern, String queryText) {
        Set<Long> ids = new HashSet<>();
        Matcher matcher = pattern.matcher(queryText);
        while (matcher.find()) {
            for (int group = 1; group <= 2; group++) {
                String value = matcher.group(group);
                if (value != null) {
                    try {
                        long id = Long.parseLong(value);
                        if (id > 0) {
                            ids.add(id);
                        }
                    } catch (NumberFormatException ignored) {
                        // 超出 long 范围的数字不可能成为合法内部主键，忽略。
                    }
                }
            }
        }
        return ids;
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
