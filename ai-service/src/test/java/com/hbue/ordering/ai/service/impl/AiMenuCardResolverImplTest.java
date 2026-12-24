package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.dto.AiMenuCard;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.dto.ProductSearchDocument;
import com.hbue.ordering.product.api.searchclient.ProductSearchSourceClient;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 验证回查覆盖旧快照，失效、错位和调用失败均不展示。 */
class AiMenuCardResolverImplTest {
    private final ProductSearchSourceClient source = mock(ProductSearchSourceClient.class);
    private final AiMenuCardResolverImpl resolver = new AiMenuCardResolverImpl(source, "test-token");

    /** 构造旧价格候选，确保展示价格来自商品服务。 */
    private AiMenuCard candidate(long id) {
        return new AiMenuCard(id, 10L, 1L, "旧名称", "旧档口", "旧餐厅",
                new BigDecimal("1.00"), "", "简介");
    }

    @Test
    void usesCurrentProductAndSkipsUnavailableOrMismatchedResults() {
        var current = new ProductSearchDocument(1L, 2L, 10L, 3L, "餐厅", "", "档口", "",
                "新名称", "", "image", new BigDecimal("8.50"), 0, java.util.List.of());
        var mismatch = new ProductSearchDocument(99L, 2L, 10L, 3L, "餐厅", "", "档口", "",
                "错位", "", "", BigDecimal.ONE, 0, java.util.List.of());
        when(source.loadProductDocument("test-token", 10L, 1L)).thenReturn(ApiResponse.success(List.of(current)));
        when(source.loadProductDocument("test-token", 10L, 2L)).thenReturn(ApiResponse.success(List.of()));
        when(source.loadProductDocument("test-token", 10L, 3L)).thenReturn(ApiResponse.success(List.of(mismatch)));
        when(source.loadProductDocument("test-token", 10L, 4L)).thenThrow(new IllegalStateException());
        var cards = resolver.resolve(List.of(candidate(1), candidate(2), candidate(3), candidate(4)));
        assertEquals(1, cards.size());
        assertEquals("新名称", cards.getFirst().productName());
        assertEquals(new BigDecimal("8.50"), cards.getFirst().price());
        assertEquals("简介", cards.getFirst().description());
    }

    @Test
    void missingInternalConfigurationReturnsNoCards() {
        assertTrue(new AiMenuCardResolverImpl(source, "").resolve(List.of(candidate(1))).isEmpty());
    }
}
