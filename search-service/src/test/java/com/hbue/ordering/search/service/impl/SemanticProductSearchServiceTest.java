package com.hbue.ordering.search.service.impl;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.dto.ProductSearchDocument;
import com.hbue.ordering.product.api.searchclient.ProductSearchSourceClient;
import com.hbue.ordering.search.client.AiMenuVectorClient;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 验证语义候选回查后的商品价格、下架与范围变化处理。 */
class SemanticProductSearchServiceTest {
    private final AiMenuVectorClient vectors = mock(AiMenuVectorClient.class);
    private final ProductSearchSourceClient products = mock(ProductSearchSourceClient.class);
    private final SemanticProductSearchService service =
            new SemanticProductSearchService(vectors, new RealtimeProductLookup(products, "test"));

    /** 重复候选只回查一次，已下架商品不返回，价格取商品服务当前值。 */
    @Test
    void returnsCurrentProductsAndSkipsUnavailableCandidates() {
        var query = new AiMenuVectorClient.Query("清淡", 5, null, null, null);
        var first = new AiMenuVectorClient.Hit("menu_product", 1L, 10L, 0.9);
        var second = new AiMenuVectorClient.Hit("menu_product", 2L, 10L, 0.8);
        when(vectors.search("test", query)).thenReturn(ApiResponse.success(
                new AiMenuVectorClient.HitPage(List.of(first, first, second))));
        when(products.loadProductDocument("test", 10L, 1L)).thenReturn(ApiResponse.success(List.of(product())));
        when(products.loadProductDocument("test", 10L, 2L)).thenReturn(ApiResponse.success(List.of()));
        var hits = service.search("test", query);
        assertEquals(1, hits.size());
        assertEquals(new BigDecimal("18.50"), hits.getFirst().product().price());
        verify(products, times(1)).loadProductDocument("test", 10L, 1L);
    }

    /** 商品所属范围已变化时按最新数据过滤候选。 */
    @Test
    void filtersByCurrentCategory() {
        var query = new AiMenuVectorClient.Query("清淡", 3, null, null, 99L);
        when(vectors.search("test", query)).thenReturn(ApiResponse.success(new AiMenuVectorClient.HitPage(
                List.of(new AiMenuVectorClient.Hit("menu_product", 1L, 10L, 0.9)))));
        when(products.loadProductDocument("test", 10L, 1L)).thenReturn(ApiResponse.success(List.of(product())));
        assertTrue(service.search("test", query).isEmpty());
    }

    /** 商品回查失败时向上报告失败，避免返回不确定的商品结果。 */
    @Test
    void failsWhenCurrentProductCannotBeLoaded() {
        var query = new AiMenuVectorClient.Query("清淡", 3, null, null, null);
        when(vectors.search("test", query)).thenReturn(ApiResponse.success(new AiMenuVectorClient.HitPage(
                List.of(new AiMenuVectorClient.Hit("menu_product", 1L, 10L, 0.9)))));
        when(products.loadProductDocument("test", 10L, 1L)).thenReturn(null);
        assertThrows(IllegalStateException.class, () -> service.search("test", query));
    }

    /** 构造商品服务当前可售记录，供回查测试复用。 */
    private ProductSearchDocument product() {
        return new ProductSearchDocument(1L, 2L, 10L, 20L, "食堂", "一楼", "窗口",
                "主食", "米饭", "", "", new BigDecimal("18.50"), 1, List.of());
    }
}
