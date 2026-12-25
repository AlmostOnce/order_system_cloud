package com.hbue.ordering.search.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.dto.ProductSearchDocument;
import com.hbue.ordering.product.api.dto.SearchContextTurn;
import com.hbue.ordering.product.api.dto.SearchIntent;
import com.hbue.ordering.product.api.support.SearchContextSlotMerger;
import com.hbue.ordering.search.client.AiMenuVectorClient;
import com.hbue.ordering.search.config.SearchHybridProperties;
import com.hbue.ordering.search.service.ProductHybridSearchService;
import com.hbue.ordering.search.service.ProductSearchService;
import com.hbue.ordering.search.service.SearchIntentResolver;
import com.hbue.ordering.search.support.RrfFusion;
import com.hbue.ordering.search.vo.ProductSearchPageVO;
import com.hbue.ordering.search.vo.ProductSearchResultVO;
import com.hbue.ordering.search.vo.SearchMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 语义混合检索实现。
 *
 * <p>检索路径按开关组合成三种模式：</p>
 * <ul>
 *   <li><b>纯关键词</b>：没有自然语言查询，或语义链路整体关闭。直接调用既有关键词检索，
 *       行为与改造前完全一致，不引入任何额外调用。</li>
 *   <li><b>查询理解 + 关键词</b>：只开启查询理解时，解析出的意图用于扩展关键词与追加
 *       价格、口味过滤，仍由 ES 单路出结果。</li>
 *   <li><b>混合</b>：关键词与向量两路召回后按 RRF 融合，融合结果先逐条回查商品服务
 *       取实时数据并过滤，再按页切片返回。</li>
 * </ul>
 *
 * <p><b>降级顺序</b>：查询理解失败 → 按原句关键词检索；向量路失败 → 只保留关键词候选；
 * ES 关键词路失败但向量路可用 → 只保留向量候选；两路同时失败 → 抛出 503 业务异常而不伪造空结果；
 * 实时回查失败 → 整个请求失败。语义链路不可用不会让学生搜不到菜，但也不会用过期快照冒充实时商品。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Service
public class ProductHybridSearchServiceImpl implements ProductHybridSearchService {

    /**
     * 日志对象。只记录模式、降级原因与候选数量，不记录用户查询正文。
     */
    private static final Logger log = LoggerFactory.getLogger(ProductHybridSearchServiceImpl.class);

    /**
     * 向量候选数量上限。AI 服务对 topK 有硬上限（默认 20，且上限本身不超过 100），超过会被拒绝，因此这里先夹取。
     */
    private static final int MAX_VECTOR_TOP_K = 20;

    /**
     * 关键词检索服务，提供 ES 候选召回。
     */
    private final ProductSearchService searchService;

    /**
     * 向量候选客户端。
     */
    private final AiMenuVectorClient vectors;

    /**
     * 检索意图解析服务。
     */
    private final SearchIntentResolver intentResolver;

    /**
     * 商品实时回查组件。
     */
    private final RealtimeProductLookup lookup;

    /**
     * 混合检索配置。
     */
    private final SearchHybridProperties properties;

    /**
     * 创建混合检索服务。
     *
     * @param searchService   关键词检索服务
     * @param vectors         向量候选客户端
     * @param intentResolver  检索意图解析服务
     * @param lookup          商品实时回查组件
     * @param properties      混合检索配置
     */
    public ProductHybridSearchServiceImpl(ProductSearchService searchService, AiMenuVectorClient vectors,
                                           SearchIntentResolver intentResolver, RealtimeProductLookup lookup,
                                           SearchHybridProperties properties) {
        this.searchService = searchService;
        this.vectors = vectors;
        this.intentResolver = intentResolver;
        this.lookup = lookup;
        this.properties = properties;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public ProductSearchPageVO search(String keyword, String naturalQuery, Long restaurantId, Long windowId,
                                      Long categoryId, int page, int size, String authorization) {
        return search(keyword, naturalQuery, restaurantId, windowId, categoryId, page, size, authorization,
                List.of());
    }

    /**
     * {@inheritDoc}
     *
     * <p>多轮追问下的召回词处理：当用户只输入追问短句（如「再便宜点」）而没有显式 q 关键词时，
     * 不能把「再便宜点」直接当作 ES 的 must 主查询词，否则历史「鸡肉」等菜名条件会丢失导致搜不到菜。
     * 此时用合并后意图的前几个有效关键词拼成 ES 主查询词；向量路则优先使用带历史原句的改写句。</p>
     */
    @Override
    public ProductSearchPageVO search(String keyword, String naturalQuery, Long restaurantId, Long windowId,
                                      Long categoryId, int page, int size, String authorization,
                                      List<SearchContextTurn> context) {
        String trimmedKeyword = keyword == null ? "" : keyword.trim();
        String trimmedNatural = naturalQuery == null ? "" : naturalQuery.trim();
        if (trimmedKeyword.isEmpty() && trimmedNatural.isEmpty()) {
            // q 改为可选后由这里兜底判空：必须抛业务异常走 400，不能抛 IllegalArgumentException
            // 被全局 Exception 兜底映射成 500。
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "搜索关键词不能为空");
        }

        List<SearchContextTurn> cleanContext = SearchContextSlotMerger.sanitizeContext(context);
        boolean hybridEnabled = properties.getHybrid().isEnabled();
        boolean intentEnabled = properties.getHybrid().isIntentEnabled();

        // 仅关键词查询：完全走既有路径，不触发任何模型与向量调用。
        if (trimmedNatural.isEmpty()) {
            return searchService.search(trimmedKeyword, restaurantId, windowId, categoryId, page, size);
        }
        // 语义链路整体关闭：自然语言原句作为关键词走 ES，行为等同于用户直接输入这句话。
        if (!hybridEnabled && !intentEnabled) {
            return searchService.search(trimmedNatural, restaurantId, windowId, categoryId, page, size);
        }

        // 无上下文时调用原两参接口（保留原有单轮缓存键与既有测试桩兼容），有上下文才走三参接口。
        SearchIntentResolver.ResolvedIntent resolved;
        if (!intentEnabled) {
            resolved = new SearchIntentResolver.ResolvedIntent(SearchIntent.empty(), false, "INTENT_DISABLED");
        } else if (cleanContext.isEmpty()) {
            resolved = intentResolver.resolve(authorization, trimmedNatural);
        } else {
            resolved = intentResolver.resolve(authorization, trimmedNatural, cleanContext);
        }
        SearchIntent intent = resolved.intent();

        // 显式范围优先于模型抽取的范围；抽取出的编号必须在索引中真实存在，否则丢弃该条件。
        // 存在性校验本身也访问 ES，失败时同样只丢弃抽取条件，不能因此中断向量路降级。
        Long effectiveWindowId = windowId != null ? windowId : resolveExtractedWindowId(intent.windowId());
        Long effectiveCategoryId = categoryId != null ? categoryId : resolveExtractedCategoryId(intent.categoryId());

        // 关键词路以显式关键词为主；多轮追问没有显式关键词时优先用合并后的关键词，避免拿纯追问词搜不到菜。
        String esKeyword;
        if (!trimmedKeyword.isEmpty()) {
            esKeyword = trimmedKeyword;
        } else if (!cleanContext.isEmpty() && !intent.keywords().isEmpty()) {
            esKeyword = limitUtf16(String.join(" ", intent.keywords().stream().limit(3).toList()), 80);
        } else {
            esKeyword = trimmedNatural;
        }
        // 向量路优先用上下文改写句；旧版服务未返回改写句时退回本地拼接结果，最后才退回本轮原句。
        String vectorQuery = resolved.rewrittenQuery() != null && !resolved.rewrittenQuery().isBlank()
                ? resolved.rewrittenQuery()
                : (cleanContext.isEmpty() ? trimmedNatural
                        : SearchContextSlotMerger.rewriteQuery(cleanContext, trimmedNatural));

        if (!hybridEnabled) {
            return searchWithIntent(esKeyword, intent, restaurantId, effectiveWindowId, effectiveCategoryId,
                    page, size, resolved);
        }
        return searchHybrid(esKeyword, vectorQuery, intent, restaurantId, effectiveWindowId,
                effectiveCategoryId, page, size, authorization, resolved);
    }

    /**
     * 按 UTF-16 长度安全截断字符串，避免末尾高代理字符被劈开。
     */
    private static String limitUtf16(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int end = max;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    /**
     * 校验模型抽取的窗口编号是否可检索；ES 异常时按不存在处理（丢弃该抽取条件）。
     *
     * @param windowId 抽取的窗口编号，可为空
     * @return 校验通过时返回窗口编号，否则返回 null
     */
    private Long resolveExtractedWindowId(Long windowId) {
        if (windowId == null) {
            return null;
        }
        try {
            return searchService.existsSearchableWindow(windowId) ? windowId : null;
        } catch (RuntimeException exception) {
            log.warn("校验抽取窗口存在性失败，丢弃该抽取条件，windowId={}，exceptionType={}",
                    windowId, exception.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * 校验模型抽取的分类编号是否可检索；ES 异常时按不存在处理（丢弃该抽取条件）。
     *
     * @param categoryId 抽取的分类编号，可为空
     * @return 校验通过时返回分类编号，否则返回 null
     */
    private Long resolveExtractedCategoryId(Long categoryId) {
        if (categoryId == null) {
            return null;
        }
        try {
            return searchService.existsSearchableCategory(categoryId) ? categoryId : null;
        } catch (RuntimeException exception) {
            log.warn("校验抽取分类存在性失败，丢弃该抽取条件，categoryId={}，exceptionType={}",
                    categoryId, exception.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * 查询理解 + 关键词检索：只走 ES 单路，意图用于扩展关键词与追加过滤条件。
     *
     * @param esKeyword    ES 主查询词
     * @param intent       检索意图
     * @param restaurantId 餐厅范围
     * @param windowId     窗口范围
     * @param categoryId   分类范围
     * @param page         页码
     * @param size         每页条数
     * @param resolved     意图解析结果
     * @return 搜索分页结果
     */
    private ProductSearchPageVO searchWithIntent(String esKeyword, SearchIntent intent, Long restaurantId,
                                                 Long windowId, Long categoryId, int page, int size,
                                                 SearchIntentResolver.ResolvedIntent resolved) {
        int poolSize = poolSize(page, size);
        List<ProductSearchResultVO> candidates = searchService.searchCandidates(
                esKeyword, intent, restaurantId, windowId, categoryId, poolSize);
        List<String> candidateKeys = candidates.stream().map(this::key).toList();
        SearchMode mode = resolved.degraded() ? SearchMode.KEYWORD : SearchMode.INTENT;
        // 翻页超出候选池时直接返回空页并保持 total 与排序口径不变：原实现回退到普通 ES 分页会丢掉
        // 意图价格/口味过滤，还会让 total 在翻页中途变大，造成重复或漏页。
        List<ProductSearchResultVO> items = sliceRecheck(candidateKeys, page, size, restaurantId, windowId,
                categoryId, intent, resolveCoveredTasteTags(intent));
        return new ProductSearchPageVO(esKeyword, page, size, candidateKeys.size(), items, mode, resolved.degraded());
    }

    /**
     * 混合检索：关键词与向量两路召回，RRF 融合后分页并回查实时数据。
     *
     * @param esKeyword    ES 主查询词
     * @param vectorQuery  向量查询文本
     * @param intent       检索意图
     * @param restaurantId 餐厅范围
     * @param windowId     窗口范围
     * @param categoryId   分类范围
     * @param page         页码
     * @param size         每页条数
     * @param authorization 当前请求的 Authorization 头原文
     * @param resolved     意图解析结果
     * @return 搜索分页结果
     */
    private ProductSearchPageVO searchHybrid(String esKeyword, String vectorQuery, SearchIntent intent,
                                             Long restaurantId, Long windowId, Long categoryId, int page, int size,
                                             String authorization, SearchIntentResolver.ResolvedIntent resolved) {
        int poolSize = poolSize(page, size);
        // 关键词路独立失败隔离：ES 不可用时仍可用向量候选出结果，不能让整次搜索直接抛错。
        boolean keywordFailed = false;
        List<String> keywordKeys = List.of();
        try {
            keywordKeys = searchService.searchCandidates(
                            esKeyword, intent, restaurantId, windowId, categoryId, poolSize)
                    .stream().map(this::key).toList();
        } catch (RuntimeException exception) {
            keywordFailed = true;
            log.warn("关键词候选召回失败，尝试仅向量路降级，exceptionType={}", exception.getClass().getSimpleName());
        }

        // 向量路独立失败：只标记降级，不影响关键词路结果。
        boolean vectorFailed = false;
        List<String> vectorKeys = List.of();
        try {
            int topK = Math.max(1, Math.min(properties.getHybrid().getVectorTopK(), MAX_VECTOR_TOP_K));
            ApiResponse<AiMenuVectorClient.HitPage> response = vectors.search(authorization,
                    new AiMenuVectorClient.Query(vectorQuery, topK, windowId, restaurantId, categoryId));
            if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                    || response.getData() == null || response.getData().hits() == null) {
                vectorFailed = true;
            } else {
                vectorKeys = response.getData().hits().stream()
                        .filter(hit -> hit != null && "menu_product".equals(hit.sourceType())
                                && hit.productId() != null && hit.productId() > 0
                                && hit.windowId() != null && hit.windowId() > 0)
                        .map(hit -> hit.windowId() + ":" + hit.productId())
                        .distinct()
                        .toList();
            }
        } catch (RuntimeException exception) {
            vectorFailed = true;
            log.warn("向量召回失败，按关键词结果降级，exceptionType={}", exception.getClass().getSimpleName());
        }

        // 两路都失败时不能返回「空结果成功」，否则下游故障会被伪装成「没有这道菜」。
        if (keywordFailed && vectorFailed) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "搜索服务暂时不可用，请稍后重试");
        }

        // 一路失败时该路候选为空，RRF 自然退化为另一路的原始顺序。
        List<RrfFusion.Fused> fused = RrfFusion.fuse(keywordKeys, vectorKeys,
                properties.getHybrid().getKeywordWeight(), properties.getHybrid().getVectorWeight(),
                properties.getHybrid().getRrfK());
        List<String> fusedKeys = fused.stream().map(RrfFusion.Fused::key).toList();
        List<ProductSearchResultVO> items = sliceRecheck(fusedKeys, page, size, restaurantId, windowId,
                categoryId, intent, resolveCoveredTasteTags(intent));

        boolean degraded = resolved.degraded() || vectorFailed || keywordFailed;
        SearchMode mode;
        if (vectorFailed) {
            mode = SearchMode.HYBRID_FALLBACK_KEYWORD;
        } else if (keywordFailed) {
            mode = SearchMode.HYBRID_FALLBACK_VECTOR;
        } else {
            mode = SearchMode.HYBRID;
        }
        return new ProductSearchPageVO(esKeyword, page, size, fusedKeys.size(), items, mode, degraded);
    }

    /**
     * 对候选键列表先按实时数据过滤，再按页切片。
     *
     * <p>顺序修正原因：旧实现先切片再回查过滤，被下架、超价或口味不符的候选被丢弃后当前页
     * 会缩水且不会从后续候选补位，导致用户看到不足一页甚至空页但 total 仍显示有货。
     * 现改为按融合顺序逐条回查，把通过过滤的候选依次收进列表，凑满「当前页结束位置」即停止，
     * 最后按页下标切片；被过滤候选由后面的候选前移补位。</p>
     *
     * <p>调用量与越界行为：只回查到 {@code (page-1)*size + size} 条有效候选为止，首页正常数据下
     * 回查次数与旧实现一致；最坏情况（大量候选被过滤）不超过候选池上限。越界页直接返回空列表，
     * 不切换排序口径。{@code total} 仍由调用方按候选池大小给出，不因回查过滤而改变。</p>
     *
     * @param candidateKeys    有序候选键
     * @param page             页码
     * @param size             每页条数
     * @param restaurantId     餐厅范围
     * @param windowId         窗口范围
     * @param categoryId       分类范围
     * @param intent           检索意图，可为空
     * @param coveredTasteTags 索引中有覆盖的包含类口味标签集合，永不为 null
     * @return 当前页可展示的实时商品
     */
    private List<ProductSearchResultVO> sliceRecheck(List<String> candidateKeys, int page, int size,
                                                      Long restaurantId, Long windowId, Long categoryId,
                                                      SearchIntent intent, Set<String> coveredTasteTags) {
        long fromLong = (long) Math.max(0, page - 1) * Math.max(1, size);
        if (fromLong >= candidateKeys.size()) {
            return List.of();
        }
        int from = (int) fromLong;
        // 最多需要 from+size 条有效候选即可确定当前页；按候选总数收敛，避免无意义的边界值。
        int needed = (int) Math.min((long) candidateKeys.size(), fromLong + Math.max(1, size));
        List<ProductSearchResultVO> accepted = new ArrayList<>(needed);
        for (String key : candidateKeys) {
            if (accepted.size() >= needed) {
                break;
            }
            ProductSearchResultVO item = recheckOne(key, restaurantId, windowId, categoryId, intent, coveredTasteTags);
            if (item != null) {
                accepted.add(item);
            }
        }
        if (from >= accepted.size()) {
            return List.of();
        }
        return List.copyOf(accepted.subList(from, accepted.size()));
    }

    /**
     * 回查单个候选的实时商品并按当前范围与意图过滤。
     *
     * <p>索引与向量里的快照可能滞后，因此价格、可售状态与所属范围一律以商品服务当前
     * 数据为准；已下架的候选直接返回 null 由调用方跳过，不返回快照冒充实时结果。</p>
     *
     * <p>口味硬过滤只在 {@code search.hybrid.taste-filter-enabled=true} 时执行，并与 ES 的
     * 过滤规则保持完全一致；索引中无覆盖的包含标签已在 ES 侧降级为软过滤，这里同步跳过，
     * 避免向量候选绕过约束或再次被清空。</p>
     *
     * @param key              候选标识，格式为 {@code windowId:productId}
     * @param restaurantId     餐厅范围
     * @param windowId         窗口范围
     * @param categoryId       分类范围
     * @param intent           检索意图，可为空
     * @param coveredTasteTags 索引中有覆盖的包含类口味标签集合，永不为 null
     * @return 通过过滤的实时商品；格式非法、已下架或不满足条件时返回 null
     */
    private ProductSearchResultVO recheckOne(String key, Long restaurantId, Long windowId,
                                              Long categoryId, SearchIntent intent,
                                              Set<String> coveredTasteTags) {
        String[] parts = key.split(":");
        if (parts.length != 2) {
            return null;
        }
        Long currentWindowId;
        Long productId;
        try {
            currentWindowId = Long.parseLong(parts[0]);
            productId = Long.parseLong(parts[1]);
        } catch (NumberFormatException exception) {
            return null;
        }
        ProductSearchDocument current = lookup.load(currentWindowId, productId);
        // 已下架或不再属于该窗口：跳过该候选。
        if (current == null) {
            return null;
        }
        if (restaurantId != null && !restaurantId.equals(current.restaurantId())) {
            return null;
        }
        if (windowId != null && !windowId.equals(current.windowId())) {
            return null;
        }
        if (categoryId != null && !categoryId.equals(current.categoryId())) {
            return null;
        }
        if (intent != null) {
            if (intent.minPrice() != null
                    && (current.price() == null || current.price().compareTo(intent.minPrice()) < 0)) {
                return null;
            }
            if (intent.maxPrice() != null
                    && (current.price() == null || current.price().compareTo(intent.maxPrice()) > 0)) {
                return null;
            }
            if (properties.getHybrid().isTasteFilterEnabled()
                    && !matchesTasteTags(current, intent, coveredTasteTags)) {
                return null;
            }
        }
        return new ProductSearchResultVO(current.productId(), current.windowId(),
                current.restaurantId(), current.restaurantName(), current.restaurantLocation(),
                current.windowName(), current.categoryName(), current.productName(),
                current.description(), current.imageUrl(), current.price());
    }

    /**
     * 解析本次检索需要执行的包含类口味硬过滤标签集合（索引中确有覆盖的子集）。
     *
     * <p>降级与失败行为：</p>
     * <ul>
     *   <li>意图没有包含类口味标签时不调用检索服务，直接返回空集合；</li>
     *   <li>检索服务返回覆盖集合时原样使用：不在集合中的标签视为索引无覆盖，ES 与回查都按软过滤处理；</li>
     *   <li>检索服务返回 null（测试桩或旧实现）时按全部标签均有覆盖处理，保持原硬过滤行为；</li>
     *   <li>覆盖探测抛异常时按全部无覆盖降级，只影响口味精确性，不让搜索因辅助判断失败而不可用。</li>
     * </ul>
     *
     * @param intent 检索意图，可为空
     * @return 需要硬过滤的包含类口味标签集合，永不为 null
     */
    private Set<String> resolveCoveredTasteTags(SearchIntent intent) {
        if (intent == null || intent.tasteTags().isEmpty()
                || !properties.getHybrid().isTasteFilterEnabled()) {
            return Set.of();
        }
        Set<String> requested = new LinkedHashSet<>(intent.tasteTags());
        try {
            Set<String> covered = searchService.resolveCoveredTasteTags(requested);
            return covered == null ? requested : covered;
        } catch (RuntimeException exception) {
            log.warn("口味标签索引覆盖检测失败，按无覆盖降级为软过滤，exceptionType={}",
                    exception.getClass().getSimpleName());
            return Set.of();
        }
    }

    /**
     * 按 ES 同款规则校验实时商品的口味标签：有索引覆盖的包含项须全部具备，排除项只检查固定口味。
     *
     * <p>包含过滤使用全部可选口味 {@code tasteTags}，排除过滤使用 {@code mandatoryTasteTags}，
     * 与 ES 的 {@code terms} / {@code must_not terms} 条件保持完全一致。索引中无覆盖的包含标签
     * 已降级为软排序，这里同步跳过；排除条件不受覆盖情况影响，始终执行。</p>
     *
     * @param current          商品实时快照
     * @param intent           检索意图
     * @param coveredTasteTags 索引中有覆盖的包含类口味标签集合
     * @return 满足口味包含/排除条件时返回 true
     */
    private boolean matchesTasteTags(ProductSearchDocument current, SearchIntent intent,
                                      Set<String> coveredTasteTags) {
        List<String> currentTags = current.tasteTags() == null ? List.of() : current.tasteTags();
        for (String required : intent.tasteTags()) {
            if (coveredTasteTags.contains(required) && !currentTags.contains(required)) {
                return false;
            }
        }
        List<String> mandatoryTags = current.mandatoryTasteTags() == null
                ? List.of() : current.mandatoryTasteTags();
        for (String excluded : intent.excludeTasteTags()) {
            if (mandatoryTags.contains(excluded)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 计算候选池大小。
     *
     * <p>至少覆盖当前页所需条数，深页按页码放大；同时受 {@code maxPoolSize} 硬上限约束，
     * 避免深分页把下游调用量放大到不可控。用 long 计算乘法防止极端 page 值溢出为负数。</p>
     *
     * @param page 页码
     * @param size 每页条数
     * @return 候选池大小
     */
    private int poolSize(int page, int size) {
        long required = (long) Math.max(1, page) * Math.max(1, size);
        long base = Math.max(Math.max(1, properties.getHybrid().getKeywordPoolSize()), required);
        int maxPool = Math.max(1, properties.getHybrid().getMaxPoolSize());
        return (int) Math.min(maxPool, base);
    }

    /**
     * 生成候选标识。
     *
     * @param candidate 候选菜品
     * @return 格式为 {@code windowId:productId} 的标识
     */
    private String key(ProductSearchResultVO candidate) {
        return candidate.windowId() + ":" + candidate.productId();
    }
}
