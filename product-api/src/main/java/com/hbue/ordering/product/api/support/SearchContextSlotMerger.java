package com.hbue.ordering.product.api.support;

import com.hbue.ordering.product.api.dto.SearchContextTurn;
import com.hbue.ordering.product.api.dto.SearchIntent;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 多轮追问的检索槽位确定性合并器。
 *
 * <p>多轮追问（如先问「15块以内不辣的鸡肉」，再追问「换成微辣的呢」「再便宜点」）对模型
 * 有很高的合并要求，本地小模型经常只抽取本轮词而丢掉历史价格上限，或在追问里没有价格时编造价格。
 * 因此本类把「本轮明确表达的槽位」与「历史继承的槽位」按确定性规则合并：</p>
 * <ul>
 *   <li><b>价格</b>：本轮出现明确金额/区间/上下限时完全以本轮为准；明确说「不限价格」时清空；
 *       本轮完全没提价格时继承上一轮价格边界，绝不采信模型在无金额原句时猜出的价格。</li>
 *   <li><b>口味</b>：按维度组（SPICE/SUGAR/TEMP/FLAVOR）覆盖——本轮指定了新辣度则替换旧辣度；
 *       同一编码包含与排斥冲突时排斥优先。</li>
     *   <li><b>窗口与分类</b>：本轮显式给出编号（经原句语境校验）则覆盖；说「不限窗口/分类」则清空；
     *       出现「窗口换成/换到」「分类改成」等改口替换信号时不继承旧编号（原句有明确编号取最后一次
     *       出现的编号，否则清空）；未提及则继承。</li>
 *   <li><b>关键词</b>：剔除「便宜点」这类纯修饰词；历史关键词若被本轮明确说「不要/不吃」则移除；
 *       出现「换成/改成」时以本轮新菜名关键词为主，否则本轮关键词优先、历史关键词补充（最多 8 个）。</li>
 * </ul>
 *
 * <p>本类是无状态纯函数工具，不调用模型与外部服务，可同时供 ai-service 结果后处理与
 * search-service 降级兜底复用。</p>
 *
 * @author order-system
 * @date 2026-12-25
 */
public final class SearchContextSlotMerger {

    /**
     * 单次请求最多携带的历史轮数（超出时保留最近的 3 轮，防止上下文膨胀放大模型输入成本）。
     */
    public static final int MAX_CONTEXT_TURNS = 3;

    /**
     * 合并改写后用于向量召回的自然语言文本最大长度。
     */
    public static final int MAX_REWRITTEN_QUERY_LENGTH = 120;

    /** 「价格不限/取消价格限制」句式。 */
    private static final Pattern PRICE_CLEAR_PATTERN =
            Pattern.compile("不限价格|价格不限|取消价格|不限制价格|不限价位|多少钱都行|不限金额");

    /** 明确数字金额出现（如 15块、20元、15.5元）。 */
    private static final Pattern PRICE_AMOUNT_PATTERN =
            Pattern.compile("(?<![\\d.])\\d+(?:\\.\\d+)?\\s*(?:块钱|块|元)");

    /** 中文数字金额出现（如 十五块、二十元）。 */
    private static final Pattern CHINESE_PRICE_PATTERN =
            Pattern.compile("[一二三四五六七八九十百零两]{1,6}\\s*(?:块钱|块|元)");

    /** 价格区间：X到Y块 / 10-20元。 */
    private static final Pattern PRICE_RANGE_PATTERN = Pattern.compile(
            "(?<![\\d.])(\\d+(?:\\.\\d+)?)\\s*(?:(?:到|至)\\s*|[-~]\\s*)(\\d+(?:\\.\\d+)?)\\s*(?:块钱|块|元)");

    /** 价格上限：X块以内 / 不超过X块 / 最多15元。 */
    private static final Pattern PRICE_UPPER_PATTERN = Pattern.compile(
            "(?<![\\d.])(\\d+(?:\\.\\d+)?)\\s*(?:块钱|块|元)\\s*(?:以内|以下|之内|不到|不超过|不高于|封顶|最多|至多)"
                    + "|(?:不超过|不高于|低于|小于|最多|至多|封顶)\\s*(\\d+(?:\\.\\d+)?)\\s*(?:块钱|块|元)?");

    /** 价格下限：X块以上 / 至少15元 / 超过20块。 */
    private static final Pattern PRICE_LOWER_PATTERN = Pattern.compile(
            "(?<![\\d.])(\\d+(?:\\.\\d+)?)\\s*(?:块钱|块|元)\\s*(?:以上|起|起步)"
                    + "|(?:超过|大于|至少)\\s*(\\d+(?:\\.\\d+)?)\\s*(?:块钱|块|元)?");

    /** 模糊价格「X元左右」：不设置硬价格边界。 */
    private static final Pattern PRICE_AROUND_PATTERN =
            Pattern.compile("(?<![\\d.])\\d+(?:\\.\\d+)?\\s*(?:块钱|块|元)\\s*(?:左右|上下|附近)");

    /** 取消窗口范围表达。 */
    private static final Pattern WINDOW_CLEAR_PATTERN =
            Pattern.compile("不限窗口|哪个窗口都行|取消窗口|不看窗口|不挑窗口|窗口不限");

    /** 取消分类范围表达。 */
    private static final Pattern CATEGORY_CLEAR_PATTERN =
            Pattern.compile("不限分类|哪个分类都行|取消分类|不挑分类|分类不限");

    /** 显式换菜名/替换信号。 */
    private static final Pattern REPLACE_KEYWORD_PATTERN =
            Pattern.compile("换成|改成|改为|换吃|改吃|换个");

    /**
     * 窗口编号的上下文表达：「3号窗口」「3窗口」或「窗口编号3」「窗口: 3」，与
     * {@link SearchIntentNormalizer} 保持完全一致，用于从原句提取用户明确改口的窗口号。
     */
    private static final Pattern WINDOW_ID_CONTEXT_PATTERN = Pattern.compile(
            "([0-9]{1,9})\\s*号?\\s*窗口|窗口\\s*(?:编号|[Ii][Dd])?\\s*[:=：#]?\\s*([0-9]{1,9})");

    /**
     * 分类编号的上下文表达，与窗口编号同理。
     */
    private static final Pattern CATEGORY_ID_CONTEXT_PATTERN = Pattern.compile(
            "([0-9]{1,9})\\s*号?\\s*分类|分类\\s*(?:编号|[Ii][Dd])?\\s*[:=：#]?\\s*([0-9]{1,9})");

    /**
     * 窗口改口替换信号：如「窗口换成手工面馆」「换到3号窗口」「改到别的窗口」。
     *
     * <p>命中该信号说明用户正在切换窗口范围；若原句没有给出可解析的新编号（如只说了窗口名
     * 「手工面馆」），宁可清空窗口条件也不应继续继承上一轮的旧窗口号，否则会拿错窗口去搜。</p>
     */
    private static final Pattern WINDOW_REPLACE_PATTERN = Pattern.compile(
            "(?:窗口|档口)\\s*(?:换成|改成|改为|换到|改到|换个|换一个)"
                    + "|(?:换成|改成|改为|换到|改到|换个|换一个)\\s*[^\\s，。,；;]{0,12}?(?:窗口|档口)");

    /**
     * 分类改口替换信号，语义与窗口替换一致。
     */
    private static final Pattern CATEGORY_REPLACE_PATTERN = Pattern.compile(
            "(?:分类|品类)\\s*(?:换成|改成|改为|换到|改到|换个|换一个)"
                    + "|(?:换成|改成|改为|换到|改到|换个|换一个)\\s*[^\\s，。,；;]{0,12}?(?:分类|品类)");

    /**
     * 纯追问修饰词：模型有时把它们当 keywords 输出，若保留会让 ES/向量去搜「便宜点」这种词，
     * 合并前过滤掉，保留历史真实菜品关键词。
     */
    private static final Set<String> MODIFIER_ONLY_KEYWORDS = Set.of(
            "便宜", "便宜点", "便宜一点", "再便宜点", "更便宜", "贵", "贵点", "贵一点", "再贵点",
            "换个", "换个口味", "换一种", "换换", "其他", "别的", "再看看", "再来", "再来点", "还有");

    private SearchContextSlotMerger() {
    }

    /**
     * 清洗并裁剪上下文列表：去 null 项、去空白历史查询、只保留最近 {@value #MAX_CONTEXT_TURNS} 轮。
     *
     * @param raw 调用方传入的原始上下文，可为 null
     * @return 不可变的安全上下文列表
     */
    public static List<SearchContextTurn> sanitizeContext(List<SearchContextTurn> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<SearchContextTurn> cleaned = new ArrayList<>();
        for (SearchContextTurn turn : raw) {
            if (turn == null || turn.query().isBlank()) {
                continue;
            }
            // 历史意图也按共享词表与边界归一化：调用方传入未归一化或脏数据时不直接进缓存键与 Prompt。
            cleaned.add(new SearchContextTurn(turn.query(), SearchIntentNormalizer.normalize(turn.intent())));
        }
        if (cleaned.size() > MAX_CONTEXT_TURNS) {
            cleaned = new ArrayList<>(cleaned.subList(cleaned.size() - MAX_CONTEXT_TURNS, cleaned.size()));
        }
        return List.copyOf(cleaned);
    }

    /**
     * 将本轮抽取意图与历史上下文做槽位合并。
     *
     * <p>调用约定：{@code currentTurnIntent} 应为模型对「本轮追问」抽取并经一次
     * {@link SearchIntentNormalizer#normalize(SearchIntent, String)} 原句校正后的意图；
     * 本方法在其之上再做跨轮继承与维度覆盖，保证模型漏掉或幻觉出的槽位有确定边界。</p>
     *
     * @param rawContext        历史上下文轮次，可为空
     * @param currentTurnIntent 本轮追问经模型抽取和单句归一化后的意图，可为 null
     * @param currentQuery      本轮用户原始查询（已做输入清洗），可为 null
     * @return 合并并完整归一化后的检索意图，永不为 null
     */
    public static SearchIntent merge(List<SearchContextTurn> rawContext, SearchIntent currentTurnIntent,
                                     String currentQuery) {
        List<SearchContextTurn> context = sanitizeContext(rawContext);
        String queryText = currentQuery == null ? "" : currentQuery;
        SearchIntent now = SearchIntentNormalizer.normalize(currentTurnIntent, queryText);
        if (context.isEmpty()) {
            return now;
        }

        // 取最后一轮的意图作为已累积的历史状态（前序轮次若在各自生成时已合并，最后一轮即最新全集）。
        SearchIntent base = SearchIntentNormalizer.normalize(context.get(context.size() - 1).intent());

        BigDecimal[] prices = mergePrice(base, now, queryText);
        List<String> include = new ArrayList<>();
        List<String> exclude = mergeTaste(base, now, include);

        Long windowId = mergeScopeId(base.windowId(), now.windowId(), queryText,
                WINDOW_CLEAR_PATTERN, WINDOW_REPLACE_PATTERN, WINDOW_ID_CONTEXT_PATTERN);
        Long categoryId = mergeScopeId(base.categoryId(), now.categoryId(), queryText,
                CATEGORY_CLEAR_PATTERN, CATEGORY_REPLACE_PATTERN, CATEGORY_ID_CONTEXT_PATTERN);

        List<String> keywords = mergeKeywords(base.keywords(), now.keywords(), queryText);

        return SearchIntentNormalizer.normalize(
                new SearchIntent(keywords, prices[0], prices[1], include, exclude, windowId, categoryId));
    }

    /**
     * 构造供向量路召回的上下文改写句：把最近一轮历史查询与本轮追问拼接，
     * 避免向量模型只拿「再便宜点」「换成微辣」这种脱离主语的短句去向量库里检索。
     *
     * <p>不调用额外模型生成改写句：直接拼接原句既零成本又保留用户原词，长度截断到
     * {@value #MAX_REWRITTEN_QUERY_LENGTH} 字符以内。</p>
     *
     * @param rawContext   历史上下文，可为空
     * @param currentQuery 本轮查询
     * @return 上下文非空时返回拼接后的改写查询；上下文为空时原样返回本轮查询（null 归一为空串）
     */
    public static String rewriteQuery(List<SearchContextTurn> rawContext, String currentQuery) {
        String current = currentQuery == null ? "" : currentQuery.strip();
        List<SearchContextTurn> context = sanitizeContext(rawContext);
        if (context.isEmpty()) {
            return current;
        }
        String previous = context.get(context.size() - 1).query();
        String combined = (previous + " " + current).replaceAll("\\s+", " ").strip();
        return truncateSafely(combined, MAX_REWRITTEN_QUERY_LENGTH);
    }

    /**
     * 合并价格槽位：返回长度为 2 的数组 [minPrice, maxPrice]。
     */
    private static BigDecimal[] mergePrice(SearchIntent base, SearchIntent now, String queryText) {
        if (PRICE_CLEAR_PATTERN.matcher(queryText).find()) {
            return new BigDecimal[]{null, null};
        }
        if (PRICE_AROUND_PATTERN.matcher(queryText).find()) {
            return new BigDecimal[]{null, null};
        }
        Matcher range = PRICE_RANGE_PATTERN.matcher(queryText);
        if (range.find()) {
            BigDecimal first = new BigDecimal(range.group(1));
            BigDecimal second = new BigDecimal(range.group(2));
            return new BigDecimal[]{first.min(second), first.max(second)};
        }
        String upper = firstGroup(PRICE_UPPER_PATTERN, queryText);
        if (upper != null) {
            return new BigDecimal[]{null, new BigDecimal(upper)};
        }
        String lower = firstGroup(PRICE_LOWER_PATTERN, queryText);
        if (lower != null) {
            return new BigDecimal[]{new BigDecimal(lower), null};
        }
        // 原句有金额数字（含中文数字）但模型抽取不完整时，以模型经归一化后的非空槽位为准，
        // 缺失的另一端不继承旧边界（例如用户改说「20块以内」不能再带上旧的 minPrice=30）。
        if (PRICE_AMOUNT_PATTERN.matcher(queryText).find()
                || CHINESE_PRICE_PATTERN.matcher(queryText).find()
                || queryText.matches(".*(不超过|不高于|最多|至多|至少|低于|大于).*")) {
            return new BigDecimal[]{now.minPrice(), now.maxPrice()};
        }
        // 本轮完全没提价格：继承上一轮边界，忽略模型对「再便宜点」可能幻觉出的具体金额。
        return new BigDecimal[]{base.minPrice(), base.maxPrice()};
    }

    /**
     * 合并口味标签并同步填充 include 列表，返回 exclude 列表。
     */
    private static List<String> mergeTaste(SearchIntent base, SearchIntent now, List<String> include) {
        Set<String> replacedDimensions = new LinkedHashSet<>();
        for (String tag : now.tasteTags()) {
            replacedDimensions.add(dimensionOf(tag));
        }
        for (String tag : now.excludeTasteTags()) {
            replacedDimensions.add(dimensionOf(tag));
        }

        Set<String> mergedExclude = new LinkedHashSet<>();
        for (String tag : base.excludeTasteTags()) {
            if (!replacedDimensions.contains(dimensionOf(tag))) {
                mergedExclude.add(tag);
            }
        }
        mergedExclude.addAll(now.excludeTasteTags());

        Set<String> mergedInclude = new LinkedHashSet<>();
        for (String tag : base.tasteTags()) {
            if (!replacedDimensions.contains(dimensionOf(tag)) && !mergedExclude.contains(tag)) {
                mergedInclude.add(tag);
            }
        }
        for (String tag : now.tasteTags()) {
            if (!mergedExclude.contains(tag)) {
                mergedInclude.add(tag);
            }
        }
        include.addAll(mergedInclude);
        return new ArrayList<>(mergedExclude);
    }

    /**
     * 合并关键词列表：过滤纯修饰词、剔除本轮明确排斥的历史词、按替换/追加规则排序。
     */
    private static List<String> mergeKeywords(List<String> baseKeywords, List<String> nowKeywords,
                                              String queryText) {
        List<String> filteredNow = new ArrayList<>();
        for (String kw : nowKeywords) {
            if (!kw.isBlank() && !MODIFIER_ONLY_KEYWORDS.contains(kw)) {
                filteredNow.add(kw);
            }
        }
        List<String> remainingBase = new ArrayList<>();
        boolean removedByNegation = false;
        for (String kw : baseKeywords) {
            // 「不要鸡肉了」「不吃香菜」等明确否定本轮提到的历史关键词时，把该历史词移出。
            if (kw.length() <= 20 && (queryText.contains("不要" + kw)
                    || queryText.contains("不吃" + kw) || queryText.contains("去掉" + kw)
                    || queryText.contains("换掉" + kw))) {
                removedByNegation = true;
                continue;
            }
            remainingBase.add(kw);
        }

        Set<String> merged = new LinkedHashSet<>(filteredNow);
        if (!REPLACE_KEYWORD_PATTERN.matcher(queryText).find() && !removedByNegation) {
            // 非换菜、非否定的补充追问：把仍相关的历史关键词补在后面，让本轮新词优先占满前 8 个名额。
            merged.addAll(remainingBase);
        }
        return new ArrayList<>(merged);
    }

    /**
     * 合并窗口或分类范围编号，处理「清空 / 改口替换 / 继承」三种语义。
     *
     * <p>合并优先级与失败行为：</p>
     * <ol>
     *   <li>原句出现「不限窗口/取消分类」等清空信号：直接返回 null，忽略本轮模型抽取与历史值。</li>
     *   <li>原句出现改口替换信号（如「窗口换成手工面馆」「换到3号窗口」「分类改成面食」）：
     *       <b>禁止继承历史编号</b>。若原句能用编号语境正则解析出明确编号，取最后一次出现的编号
     *       （多编号场景如「从2号窗口换到3号窗口」以最后提到的目标为准）；原句没有明确编号
     *       （例如只说了窗口名称）则返回 null，宁可不限窗口也不拿旧窗口去搜。模型在本轮
     *       无编号原句下幻觉出的编号已由 {@link SearchIntentNormalizer#normalize(SearchIntent, String)}
     *       过滤为 null，这里不再采信。</li>
     *   <li>无替换信号：本轮经原句校验后的非空编号优先；本轮模型未抽到但原句明确出现了编号时，
     *       按原句编号补齐（确定性兜底，避免小模型漏抽导致错误继承旧范围）；否则继承历史值。</li>
     * </ol>
     *
     * @param baseId           历史上下文中的编号，可为 null
     * @param nowId            本轮模型抽取且经原句校验后的编号，可为 null
     * @param queryText        本轮用户原始查询，永不为 null（可能为空串）
     * @param clearPattern     清空信号正则
     * @param replacePattern   改口替换信号正则
     * @param idContextPattern 编号语境正则（含两个捕获组）
     * @return 合并后的范围编号，可为 null
     */
    private static Long mergeScopeId(Long baseId, Long nowId, String queryText,
                                     Pattern clearPattern, Pattern replacePattern,
                                     Pattern idContextPattern) {
        if (clearPattern.matcher(queryText).find()) {
            return null;
        }
        boolean replacing = replacePattern.matcher(queryText).find();
        List<Long> explicitIds = extractContextIds(idContextPattern, queryText);
        if (replacing) {
            // 改口场景只认原句明确编号，绝不回退继承旧编号，避免「换窗口未说编号」时搜错窗口。
            return explicitIds.isEmpty() ? null : explicitIds.get(explicitIds.size() - 1);
        }
        if (nowId != null) {
            return nowId;
        }
        if (!explicitIds.isEmpty()) {
            return explicitIds.get(explicitIds.size() - 1);
        }
        return baseId;
    }

    /**
     * 从编号语境正则中按出现顺序提取正整数编号列表（保留重复以支持「取最后一次」语义）。
     *
     * @param pattern   含最多两个捕获组的语境正则
     * @param queryText 用户原始查询
     * @return 按出现顺序排列的编号列表，永不为 null
     */
    private static List<Long> extractContextIds(Pattern pattern, String queryText) {
        List<Long> ids = new ArrayList<>();
        Matcher matcher = pattern.matcher(queryText);
        while (matcher.find()) {
            for (int group = 1; group <= 2; group++) {
                String value = matcher.group(group);
                if (value == null) {
                    continue;
                }
                try {
                    long id = Long.parseLong(value);
                    // 编号必须为正整数；0 与负数不是合法主键，超 long 范围的数字同样忽略。
                    if (id > 0) {
                        ids.add(id);
                    }
                } catch (NumberFormatException ignored) {
                    // 超出 long 范围不可能成为合法内部主键，忽略该匹配继续扫描。
                }
            }
        }
        return ids;
    }

    /**
     * 提取口味编码的维度前缀（冒号前的 SPICE/SUGAR/TEMP/FLAVOR），用于同维度替换。
     */
    private static String dimensionOf(String tag) {
        int idx = tag.indexOf(':');
        return idx > 0 ? tag.substring(0, idx) : tag;
    }

    /**
     * 取正则首个非空捕获组（支持两个分支的正则）。
     */
    private static String firstGroup(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        if (!matcher.find()) {
            return null;
        }
        return matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
    }

    /**
     * 代理对安全的字符串截断。
     */
    private static String truncateSafely(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int end = max;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }
}
