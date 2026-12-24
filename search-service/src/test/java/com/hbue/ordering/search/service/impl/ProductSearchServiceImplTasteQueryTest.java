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
     * 捕获搜索候选查询的 DSL 文本。
     *
     * @param tasteFilterEnabled 口味硬过滤开关
     * @return 查询 DSL
     */
    @SuppressWarnings("unchecked")
    private String captureQuery(boolean tasteFilterEnabled) {
        ElasticsearchOperations elasticsearch = mock(ElasticsearchOperations.class);
        SearchHits<MenuProductDocument> hits = mock(SearchHits.class);
        when(hits.getSearchHits()).thenReturn(List.of());
        ArgumentCaptor<Query> captor = ArgumentCaptor.forClass(Query.class);
        when(elasticsearch.search(captor.capture(), eq(MenuProductDocument.class))).thenReturn(hits);
        SearchHybridProperties properties = new SearchHybridProperties();
        properties.getHybrid().setTasteFilterEnabled(tasteFilterEnabled);
        ProductSearchServiceImpl service = new ProductSearchServiceImpl(elasticsearch,
                mock(ProductSearchSourceClient.class), mock(SearchIndexLock.class), mock(SearchIndexManager.class),
                JsonMapper.builder().build(), mock(RedisOperationsService.class), properties, "token");
        SearchIntent intent = new SearchIntent(List.of("不辣"), null, null,
                List.of("SPICE:NONE"), List.of("SPICE:HOT"), null, null);

        service.searchCandidates("不辣", intent, null, null, null, 10);

        return ((StringQuery) captor.getValue()).getSource();
    }
}
