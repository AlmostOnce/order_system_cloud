package com.hbue.ordering.search.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.dto.ProductSearchDocument;
import com.hbue.ordering.product.api.dto.SearchContextTurn;
import com.hbue.ordering.product.api.dto.SearchIntent;
import com.hbue.ordering.search.client.AiMenuVectorClient;
import com.hbue.ordering.search.config.SearchHybridProperties;
import com.hbue.ordering.search.service.ProductSearchService;
import com.hbue.ordering.search.service.SearchIntentResolver;
import com.hbue.ordering.search.vo.ProductSearchPageVO;
import com.hbue.ordering.search.vo.ProductSearchResultVO;
import com.hbue.ordering.search.vo.SearchMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 语义混合检索单元测试。
 *
 * <p>覆盖三条路径与降级矩阵：仅关键词时不触发模型与向量；查询理解模式回查并过滤；
 * 向量路失败降级关键词、ES 路失败降级向量、两路同时失败抛 503；口味硬过滤在实时回查
 * 对向量候选同样生效；翻页超出候选池返回空页且不切换排序与 total 口径。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
class ProductHybridSearchServiceImplTest {

    /**
     * 关键词检索服务桩。
     */
    private ProductSearchService searchService;

    /**
     * 向量候选客户端桩。
     */
    private AiMenuVectorClient vectors;

    /**
     * 意图解析服务桩。
     */
    private SearchIntentResolver intentResolver;

    /**
     * 实时回查组件桩。
     */
    private RealtimeProductLookup lookup;

    /**
     * 混合检索配置。
     */
    private SearchHybridProperties properties;

    /**
     * 被测服务。
     */
    private ProductHybridSearchServiceImpl service;

    /**
     * 初始化桩与默认关闭状态。
     */
    @BeforeEach
    void setUp() {
        searchService = mock(ProductSearchService.class);
        vectors = mock(AiMenuVectorClient.class);
        intentResolver = mock(SearchIntentResolver.class);
        lookup = mock(RealtimeProductLookup.class);
        properties = new SearchHybridProperties();
        service = new ProductHybridSearchServiceImpl(searchService, vectors, intentResolver, lookup, properties);
    }

    /**
     * 只有关键词时完全走既有链路，不触发意图与向量调用。
     */
    @Test
    void usesKeywordPathWhenNaturalQueryAbsent() {
        ProductSearchPageVO expected = new ProductSearchPageVO(
                "宫保鸡丁", 1, 20, 1, List.of(), SearchMode.KEYWORD, false);
        when(searchService.search("宫保鸡丁", null, null, null, 1, 20)).thenReturn(expected);

        ProductSearchPageVO result = service.search("宫保鸡丁", null, null, null, null, 1, 20, "Bearer t");

        assertEquals(expected, result);
        verifyNoInteractions(intentResolver);
        verifyNoInteractions(vectors);
    }

    /**
     * 语义链路关闭时把自然语言原句当关键词走 ES。
     */
    @Test
    void fallsBackToKeywordWhenSemanticDisabled() {
        ProductSearchPageVO expected = new ProductSearchPageVO(
                "清淡不辣", 1, 20, 0, List.of(), SearchMode.KEYWORD, false);
        when(searchService.search("清淡不辣", null, null, null, 1, 20)).thenReturn(expected);

        ProductSearchPageVO result = service.search(null, "清淡不辣", null, null, null, 1, 20, "Bearer t");

        assertEquals(expected, result);
        verify(searchService).search("清淡不辣", null, null, null, 1, 20);
        verifyNoInteractions(intentResolver);
        verifyNoInteractions(vectors);
    }

    /**
     * 查询理解模式下意图用于过滤，并按商品当前数据回查后展示。
     */
    @Test
    void appliesIntentFiltersAndRechecksInIntentMode() {
        properties.getHybrid().setIntentEnabled(true);
        SearchIntent intent = new SearchIntent(List.of("清淡"), null, new BigDecimal("15.00"),
                List.of(), List.of(), 10L, null);
        when(intentResolver.resolve("Bearer t", "清淡不辣"))
                .thenReturn(new SearchIntentResolver.ResolvedIntent(intent, false, "CACHE_MISS"));
        when(searchService.existsSearchableWindow(10L)).thenReturn(true);
        when(searchService.searchCandidates(eq("清淡不辣"), eq(intent), isNull(), eq(10L), isNull(), anyInt()))
                .thenReturn(List.of(candidate(1L, 10L, "米饭", "12.00")));
        when(lookup.load(10L, 1L)).thenReturn(document(1L, 10L, 20L, "米饭", "12.00"));

        ProductSearchPageVO result = service.search(null, "清淡不辣", null, null, null, 1, 20, "Bearer t");

        assertEquals(SearchMode.INTENT, result.searchMode());
        assertEquals(1, result.items().size());
        assertEquals(new BigDecimal("12.00"), result.items().getFirst().price());
        verify(lookup).load(10L, 1L);
    }

    /**
     * 混合模式下两路候选按 RRF 融合，两路都命中的菜品排在最前。
     */
    @Test
    void fusesKeywordAndVectorPaths() {
        properties.getHybrid().setEnabled(true);
        when(searchService.searchCandidates(anyString(), any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of(candidate(1L, 10L, "米饭", "18.00"),
                        candidate(2L, 10L, "面条", "12.00")));
        when(vectors.search(anyString(), any(AiMenuVectorClient.Query.class)))
                .thenReturn(ApiResponse.success(new AiMenuVectorClient.HitPage(List.of(
                        new AiMenuVectorClient.Hit("menu_product", 2L, 10L, 0.9),
                        new AiMenuVectorClient.Hit("menu_product", 3L, 10L, 0.8)))));
        when(lookup.load(10L, 1L)).thenReturn(document(1L, 10L, 20L, "米饭", "18.00"));
        when(lookup.load(10L, 2L)).thenReturn(document(2L, 10L, 20L, "面条", "12.00"));
        when(lookup.load(10L, 3L)).thenReturn(document(3L, 10L, 20L, "盖浇饭", "15.00"));

        ProductSearchPageVO result = service.search(null, "清淡", null, null, null, 1, 20, "Bearer t");

        assertEquals(SearchMode.HYBRID, result.searchMode());
        assertEquals(3, result.total());
        assertEquals(2L, result.items().getFirst().productId());
    }

    /**
     * 向量路失败时降级为关键词结果，并如实标记为降级模式。
     */
    @Test
    void degradesWhenVectorPathFails() {
        properties.getHybrid().setEnabled(true);
        when(searchService.searchCandidates(anyString(), any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of(candidate(1L, 10L, "米饭", "18.00")));
        when(vectors.search(anyString(), any(AiMenuVectorClient.Query.class)))
                .thenThrow(new IllegalStateException("AI 服务不可用"));
        when(lookup.load(10L, 1L)).thenReturn(document(1L, 10L, 20L, "米饭", "18.00"));

        ProductSearchPageVO result = service.search(null, "清淡", null, null, null, 1, 20, "Bearer t");

        assertEquals(SearchMode.HYBRID_FALLBACK_KEYWORD, result.searchMode());
        assertTrue(result.degraded());
        assertEquals(1, result.items().size());
    }

    /**
     * ES 关键词路失败但向量可用时，降级为纯向量候选并如实标记模式。
     */
    @Test
    void degradesToVectorWhenKeywordPathFails() {
        properties.getHybrid().setEnabled(true);
        when(searchService.searchCandidates(anyString(), any(), any(), any(), any(), anyInt()))
                .thenThrow(new IllegalStateException("ES 不可用"));
        when(vectors.search(anyString(), any(AiMenuVectorClient.Query.class)))
                .thenReturn(ApiResponse.success(new AiMenuVectorClient.HitPage(List.of(
                        new AiMenuVectorClient.Hit("menu_product", 3L, 10L, 0.88)))));
        when(lookup.load(10L, 3L)).thenReturn(document(3L, 10L, 20L, "盖浇饭", "15.00"));

        ProductSearchPageVO result = service.search(null, "盖饭", null, null, null, 1, 20, "Bearer t");

        assertEquals(SearchMode.HYBRID_FALLBACK_VECTOR, result.searchMode());
        assertTrue(result.degraded());
        assertEquals(1, result.items().size());
        assertEquals(3L, result.items().getFirst().productId());
    }

    /**
     * 两路召回同时失败时抛出 503 业务异常，不能返回空结果把故障伪装成无菜可搜。
     */
    @Test
    void failsWithServiceUnavailableWhenBothPathsFail() {
        properties.getHybrid().setEnabled(true);
        when(searchService.searchCandidates(anyString(), any(), any(), any(), any(), anyInt()))
                .thenThrow(new IllegalStateException("ES 不可用"));
        when(vectors.search(anyString(), any(AiMenuVectorClient.Query.class)))
                .thenThrow(new IllegalStateException("AI 服务不可用"));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.search(null, "盖饭", null, null, null, 1, 20, "Bearer t"));

        assertEquals(CommonErrorCode.SERVICE_UNAVAILABLE.code(), error.getErrorCode().code());
        verifyNoInteractions(lookup);
    }

    /**
     * 回查时商品已下架的候选被跳过，不用过期快照冒充实时结果。
     */
    @Test
    void skipsUnavailableProductsOnRecheck() {
        properties.getHybrid().setEnabled(true);
        when(searchService.searchCandidates(anyString(), any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of(candidate(1L, 10L, "米饭", "18.00")));
        when(vectors.search(anyString(), any(AiMenuVectorClient.Query.class)))
                .thenReturn(ApiResponse.success(new AiMenuVectorClient.HitPage(List.of())));
        when(lookup.load(10L, 1L)).thenReturn(null);

        ProductSearchPageVO result = service.search(null, "清淡", null, null, null, 1, 20, "Bearer t");

        assertTrue(result.items().isEmpty());
        assertEquals(1, result.total());
    }

    /**
     * 意图中的价格区间在实时回查时再次生效：超价菜品被过滤，不返回给用户。
     */
    @Test
    void filtersProductsOutsideIntentPriceRange() {
        properties.getHybrid().setEnabled(true);
        properties.getHybrid().setIntentEnabled(true);
        SearchIntent intent = new SearchIntent(List.of(), null, new BigDecimal("15.00"),
                List.of(), List.of(), null, null);
        when(intentResolver.resolve("Bearer t", "十五块以内"))
                .thenReturn(new SearchIntentResolver.ResolvedIntent(intent, false, "CACHE_MISS"));
        when(searchService.searchCandidates(anyString(), any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of(candidate(1L, 10L, "米饭", "18.00")));
        when(vectors.search(anyString(), any(AiMenuVectorClient.Query.class)))
                .thenReturn(ApiResponse.success(new AiMenuVectorClient.HitPage(List.of())));
        when(lookup.load(10L, 1L)).thenReturn(document(1L, 10L, 20L, "米饭", "18.00"));

        ProductSearchPageVO result = service.search(null, "十五块以内", null, null, null, 1, 20, "Bearer t");

        assertTrue(result.items().isEmpty());
    }

    /**
     * 开启口味硬过滤后，实时回查对向量/融合候选执行与 ES 一致的包含与排除规则：
     * 包含用全部可选口味，排除只检查固定口味，可调辣度的菜品不会被误杀。
     */
    @Test
    void appliesTasteFilterOnRecheckWhenEnabled() {
        properties.getHybrid().setEnabled(true);
        properties.getHybrid().setIntentEnabled(true);
        properties.getHybrid().setTasteFilterEnabled(true);
        SearchIntent intent = new SearchIntent(List.of(), null, null,
                List.of("SPICE:NONE"), List.of("SPICE:HOT"), null, null);
        when(intentResolver.resolve("Bearer t", "不辣"))
                .thenReturn(new SearchIntentResolver.ResolvedIntent(intent, false, "CACHE_MISS"));
        when(searchService.resolveCoveredTasteTags(anyCollection())).thenReturn(Set.of("SPICE:NONE"));
        when(searchService.searchCandidates(anyString(), any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of(candidate(1L, 10L, "可调辣度菜", "15.00"),
                        candidate(2L, 10L, "清蒸菜", "12.00"),
                        candidate(3L, 10L, "固定香辣菜", "14.00")));
        when(vectors.search(anyString(), any(AiMenuVectorClient.Query.class)))
                .thenReturn(ApiResponse.success(new AiMenuVectorClient.HitPage(List.of())));
        when(lookup.load(10L, 1L)).thenReturn(new ProductSearchDocument(
                1L, 2L, 10L, 20L, "食堂", "一楼", "窗口", "主食", "可调辣度菜", "", "", new BigDecimal("15.00"), 1,
                List.of("SPICE:NONE", "SPICE:HOT"), List.of()));
        when(lookup.load(10L, 2L)).thenReturn(new ProductSearchDocument(
                2L, 2L, 10L, 20L, "食堂", "一楼", "窗口", "主食", "清蒸菜", "", "", new BigDecimal("12.00"), 1,
                List.of("SPICE:NONE"), List.of("SPICE:NONE")));
        when(lookup.load(10L, 3L)).thenReturn(new ProductSearchDocument(
                3L, 2L, 10L, 20L, "食堂", "一楼", "窗口", "主食", "固定香辣菜", "", "", new BigDecimal("14.00"), 1,
                List.of("SPICE:NONE", "SPICE:HOT"), List.of("SPICE:HOT")));

        ProductSearchPageVO result = service.search(null, "不辣", null, null, null, 1, 20, "Bearer t");

        assertEquals(2, result.items().size());
        assertEquals(1L, result.items().get(0).productId());
        assertEquals(2L, result.items().get(1).productId());
    }

    /**
     * 索引中无覆盖的包含口味标签降级为软过滤：实时回查同步跳过该标签，不再把向量候选清空。
     */
    @Test
    void degradesUncoveredTasteTagToSoftFilterOnRecheck() {
        properties.getHybrid().setEnabled(true);
        properties.getHybrid().setIntentEnabled(true);
        properties.getHybrid().setTasteFilterEnabled(true);
        SearchIntent intent = new SearchIntent(List.of(), null, null,
                List.of("FLAVOR:GARLIC"), List.of(), null, null);
        when(intentResolver.resolve("Bearer t", "蒜香"))
                .thenReturn(new SearchIntentResolver.ResolvedIntent(intent, false, "CACHE_MISS"));
        // 索引中没有任何文档携带 FLAVOR:GARLIC，覆盖检测返回空集合，硬过滤降级为软过滤。
        when(searchService.resolveCoveredTasteTags(anyCollection())).thenReturn(Set.of());
        when(searchService.searchCandidates(anyString(), any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of(candidate(1L, 10L, "白切鸡", "15.00")));
        when(vectors.search(anyString(), any(AiMenuVectorClient.Query.class)))
                .thenReturn(ApiResponse.success(new AiMenuVectorClient.HitPage(List.of())));
        when(lookup.load(10L, 1L)).thenReturn(new ProductSearchDocument(
                1L, 2L, 10L, 20L, "食堂", "一楼", "窗口", "主食", "白切鸡", "", "", new BigDecimal("15.00"), 1,
                List.of(), List.of()));

        ProductSearchPageVO result = service.search(null, "蒜香", null, null, null, 1, 20, "Bearer t");

        assertEquals(1, result.items().size());
        assertEquals(1L, result.items().getFirst().productId());
    }

    /**
     * 先过滤再分页：被下架/超价过滤的候选不会让当前页缩水，后续候选前移补位。
     */
    @Test
    void backfillsFilteredCandidatesBeforePaging() {
        properties.getHybrid().setEnabled(true);
        properties.getHybrid().setIntentEnabled(true);
        SearchIntent intent = new SearchIntent(List.of(), null, new BigDecimal("15.00"),
                List.of(), List.of(), null, null);
        when(intentResolver.resolve("Bearer t", "十五块以内"))
                .thenReturn(new SearchIntentResolver.ResolvedIntent(intent, false, "CACHE_MISS"));
        when(searchService.searchCandidates(anyString(), any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of(candidate(1L, 10L, "已下架", "10.00"),
                        candidate(2L, 10L, "超价菜", "18.00"),
                        candidate(3L, 10L, "米饭", "12.00"),
                        candidate(4L, 10L, "面条", "11.00"),
                        candidate(5L, 10L, "馒头", "9.00")));
        when(vectors.search(anyString(), any(AiMenuVectorClient.Query.class)))
                .thenReturn(ApiResponse.success(new AiMenuVectorClient.HitPage(List.of())));
        when(lookup.load(10L, 1L)).thenReturn(null);
        when(lookup.load(10L, 2L)).thenReturn(document(2L, 10L, 20L, "超价菜", "18.00"));
        when(lookup.load(10L, 3L)).thenReturn(document(3L, 10L, 20L, "米饭", "12.00"));
        when(lookup.load(10L, 4L)).thenReturn(document(4L, 10L, 20L, "面条", "11.00"));
        when(lookup.load(10L, 5L)).thenReturn(document(5L, 10L, 20L, "馒头", "9.00"));

        ProductSearchPageVO first = service.search(null, "十五块以内", null, null, null, 1, 2, "Bearer t");
        ProductSearchPageVO second = service.search(null, "十五块以内", null, null, null, 2, 2, "Bearer t");

        assertEquals(2, first.items().size());
        assertEquals(3L, first.items().get(0).productId());
        assertEquals(4L, first.items().get(1).productId());
        // 第 2 页由第 5 条候选前移补位，不会因前两条被过滤而出现空页。
        assertEquals(1, second.items().size());
        assertEquals(5L, second.items().getFirst().productId());
    }

    /**
     * 翻页超出融合候选池时返回空页并保持候选总数与检索模式，不再切换成无过滤的 ES 普通分页。
     */
    @Test
    void keepsCandidateTotalAndModeBeyondPool() {
        properties.getHybrid().setEnabled(true);
        when(searchService.searchCandidates(anyString(), any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of(candidate(1L, 10L, "米饭", "18.00")));
        when(vectors.search(anyString(), any(AiMenuVectorClient.Query.class)))
                .thenReturn(ApiResponse.success(new AiMenuVectorClient.HitPage(List.of())));
        when(lookup.load(10L, 1L)).thenReturn(document(1L, 10L, 20L, "米饭", "18.00"));

        ProductSearchPageVO first = service.search(null, "米饭", null, null, null, 1, 1, "Bearer t");
        ProductSearchPageVO beyond = service.search(null, "米饭", null, null, null, 2, 1, "Bearer t");

        assertEquals(1, first.items().size());
        assertEquals(1, beyond.total());
        assertEquals(SearchMode.HYBRID, beyond.searchMode());
        assertTrue(beyond.items().isEmpty());
        verify(searchService, never()).search(anyString(), any(), any(), any(), anyInt(), anyInt());
    }

    /**
     * 多轮追问只输入「再便宜点」时，关键词路用合并后的历史菜名关键词检索，向量路用上下文改写句召回。
     */
    @Test
    void usesMergedKeywordsAndRewrittenQueryForFollowUp() {
        properties.getHybrid().setIntentEnabled(true);
        properties.getHybrid().setEnabled(true);
        List<SearchContextTurn> context = List.of(new SearchContextTurn("15块以内不辣的鸡肉",
                new SearchIntent(List.of("鸡肉", "不辣"), null, new BigDecimal("15"),
                        List.of("SPICE:NONE"), List.of(), null, null)));
        SearchIntent mergedIntent = new SearchIntent(List.of("鸡肉", "不辣"), null, new BigDecimal("15.00"),
                List.of("SPICE:NONE"), List.of(), null, null);
        when(intentResolver.resolve(eq("Bearer t"), eq("再便宜点"), any()))
                .thenReturn(new SearchIntentResolver.ResolvedIntent(mergedIntent, false, "CACHE_MISS",
                        "15块以内不辣的鸡肉 再便宜点"));
        when(searchService.searchCandidates(anyString(), any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of(candidate(1L, 10L, "白切鸡", "12.00")));
        when(vectors.search(anyString(), any(AiMenuVectorClient.Query.class)))
                .thenReturn(ApiResponse.success(new AiMenuVectorClient.HitPage(List.of())));
        when(lookup.load(10L, 1L)).thenReturn(document(1L, 10L, 20L, "白切鸡", "12.00"));

        service.search(null, "再便宜点", null, null, null, 1, 20, "Bearer t", context);

        verify(searchService).searchCandidates(eq("鸡肉 不辣"), eq(mergedIntent), isNull(), isNull(), isNull(), anyInt());
        ArgumentCaptor<AiMenuVectorClient.Query> vectorCaptor =
                ArgumentCaptor.forClass(AiMenuVectorClient.Query.class);
        verify(vectors).search(eq("Bearer t"), vectorCaptor.capture());
        assertEquals("15块以内不辣的鸡肉 再便宜点", vectorCaptor.getValue().query());
    }

    /**
     * 关键词与自然语言都为空时按业务参数错误（400）拒绝，不能抛 IllegalArgumentException 落成 500。
     */
    @Test
    void rejectsEmptyQueryWithBadRequest() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.search(null, "  ", null, null, null, 1, 20, "Bearer t"));
        assertEquals(CommonErrorCode.BAD_REQUEST.code(), error.getErrorCode().code());
        verifyNoInteractions(searchService);
    }

    /**
     * 构造候选菜品。
     *
     * @param productId 菜品编号
     * @param windowId  窗口编号
     * @param name      菜名
     * @param price     价格
     * @return 候选菜品
     */
    private ProductSearchResultVO candidate(Long productId, Long windowId, String name, String price) {
        return new ProductSearchResultVO(productId, windowId, 20L, "食堂", "一楼", "窗口", "主食",
                name, "", "", new BigDecimal(price));
    }

    /**
     * 构造商品服务当前快照。
     *
     * @param productId    菜品编号
     * @param windowId     窗口编号
     * @param restaurantId 餐厅编号
     * @param name         菜名
     * @param price        价格
     * @return 商品快照
     */
    private ProductSearchDocument document(Long productId, Long windowId, Long restaurantId, String name, String price) {
        return new ProductSearchDocument(productId, 2L, windowId, restaurantId, "食堂", "一楼", "窗口", "主食",
                name, "", "", new BigDecimal(price), 1, List.of());
    }
}
