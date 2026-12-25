package com.hbue.ordering.search.service.impl;

import com.hbue.ordering.common.redis.RedisOperationsService;
import com.hbue.ordering.product.api.dto.SearchIntent;
import com.hbue.ordering.product.api.searchclient.ProductSearchSourceClient;
import com.hbue.ordering.search.config.SearchHybridProperties;
import com.hbue.ordering.search.document.MenuProductDocument;
import com.hbue.ordering.search.support.SearchIndexLock;
import com.hbue.ordering.search.support.SearchIndexManager;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.SearchHits;
import org.springframework.data.elasticsearch.core.query.Query;
import org.springframework.data.elasticsearch.core.query.StringQuery;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 校验搜索查询 DSL 中的口味过滤规则。
 *
 * <p>固定 2026-12-24 口味硬过滤建模：包含过滤使用全部可选口味 {@code tasteTags}，
 * 排除过滤只使用固定口味 {@code mandatoryTasteTags}，开关关闭时两者都不产生条件。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
class ProductSearchServiceImplTasteQueryTest {

    /**
     * 开启口味硬过滤时，包含条件落在 tasteTags，排除条件落在 mandatoryTasteTags。
     */
    @Test
    void tasteFilterUsesTasteTagsForIncludeAndMandatoryTasteTagsForExclude() {
        String source = captureQuery(true);
        assertTrue(source.contains("{\"terms\":{\"tasteTags\":[\"SPICE:NONE\"]}}"),
                "包含过滤应使用 tasteTags：" + source);
        assertTrue(source.contains(
                        "{\"bool\":{\"must_not\":[{\"terms\":{\"mandatoryTasteTags\":[\"SPICE:HOT\"]}}]}}"),
                "排除过滤应使用 mandatoryTasteTags：" + source);
        assertFalse(source.contains("{\"must_not\":[{\"terms\":{\"tasteTags\""),
                "排除过滤不应直接使用 tasteTags：" + source);
    }

    /**
     * 关闭口味硬过滤时不产生任何口味条件，旧索引缺字段也不会清空结果。
     */
    @Test
    void tasteFilterDisabledSkipsTasteConditions() {
        String source = captureQuery(false);
        assertFalse(source.contains("tasteTags"), "关闭开关后不应出现口味条件：" + source);
        assertFalse(source.contains("mandatoryTasteTags"), "关闭开关后不应出现固定口味条件：" + source);
    }

    /**
     * 索引中无覆盖的包含标签降级为软过滤：不出现在 filter 的 terms 条件里，而是作为 should 加权项；
     * 排除条件仍按 mandatoryTasteTags 硬过滤，不受覆盖情况影响。
     */
    @Test
    void uncoveredTasteTagDegradesToSoftShouldInsteadOfHardFilter() {
        String source = captureQueryWithCoverage(true,
                new SearchIntent(List.of(), null, null,
                        List.of("FLAVOR:GARLIC"), List.of("SPICE:HOT"), null, null), false);
        assertFalse(source.contains("{\"terms\":{\"tasteTags\":[\"FLAVOR:GARLIC\"]}}"),
                "无覆盖标签不应作为硬过滤下推：" + source);
        assertTrue(source.contains("{\"term\":{\"tasteTags\":{\"value\":\"FLAVOR:GARLIC\",\"boost\":2.0}}}"),
                "无覆盖标签应降级为 should 加权：" + source);
        assertTrue(source.contains(
                        "{\"bool\":{\"must_not\":[{\"terms\":{\"mandatoryTasteTags\":[\"SPICE:HOT\"]}}]}}"),
                "排除条件仍应硬过滤：" + source);
    }

    /**
     * 捕获搜索候选查询的 DSL 文本（索引覆盖探测返回命中，所有包含标签按有覆盖处理）。
     *
     * @param tasteFilterEnabled 口味硬过滤开关
     * @return 查询 DSL
     */
    private String captureQuery(boolean tasteFilterEnabled) {
        SearchIntent intent = new SearchIntent(List.of("不辣"), null, null,
                List.of("SPICE:NONE"), List.of("SPICE:HOT"), null, null);
        return captureQueryWithCoverage(tasteFilterEnabled, intent, true);
    }

    /**
     * 捕获搜索候选查询的 DSL 文本，可指定覆盖探测结果。
     *
     * @param tasteFilterEnabled 口味硬过滤开关
     * @param intent            检索意图
     * @param covered           索引覆盖探测是否命中
     * @return 主查询（非探测查询）的 DSL
     */
    @SuppressWarnings("unchecked")
    private String captureQueryWithCoverage(boolean tasteFilterEnabled, SearchIntent intent, boolean covered) {
        ElasticsearchOperations elasticsearch = mock(ElasticsearchOperations.class);
        SearchHits<MenuProductDocument> probeHits = mock(SearchHits.class);
        when(probeHits.getTotalHits()).thenReturn(covered ? 1L : 0L);
        SearchHits<MenuProductDocument> mainHits = mock(SearchHits.class);
        when(mainHits.getSearchHits()).thenReturn(List.of());
        // 第一次 search 是口味覆盖探测（size=1），第二次才是主查询。
        when(elasticsearch.search(any(Query.class), eq(MenuProductDocument.class)))
                .thenReturn(probeHits, mainHits);
        SearchHybridProperties properties = new SearchHybridProperties();
        properties.getHybrid().setTasteFilterEnabled(tasteFilterEnabled);
        ProductSearchServiceImpl service = new ProductSearchServiceImpl(elasticsearch,
                mock(ProductSearchSourceClient.class), mock(SearchIndexLock.class), mock(SearchIndexManager.class),
                JsonMapper.builder().build(), mock(RedisOperationsService.class), properties, "token");

        service.searchCandidates("不辣", intent, null, null, null, 10);

        ArgumentCaptor<Query> captor = ArgumentCaptor.forClass(Query.class);
        org.mockito.Mockito.verify(elasticsearch, org.mockito.Mockito.atLeastOnce())
                .search(captor.capture(), eq(MenuProductDocument.class));
        List<Query> queries = captor.getAllValues();
        Query mainQuery = queries.get(queries.size() - 1);
        return ((StringQuery) mainQuery).getSource();
    }
}
