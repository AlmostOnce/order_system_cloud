package com.hbue.ordering.search.service.impl;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.dto.ProductSearchDocument;
import com.hbue.ordering.product.api.searchclient.ProductSearchSourceClient;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 商品实时回查组件 {@link RealtimeProductLookup} 单测。
 *
 * <p>原 {@code SemanticProductSearchServiceTest} 的回查口径断言迁移至此（旧独立语义接口已于
 * G10 下线）；混合检索的范围过滤与降级行为仍由 {@code ProductHybridSearchServiceImplTest} 覆盖。</p>
 */
class RealtimeProductLookupTest {

    private final ProductSearchSourceClient products = mock(ProductSearchSourceClient.class);
    private final RealtimeProductLookup lookup = new RealtimeProductLookup(products, "test");

    /** 正常回查返回商品服务当前记录，价格与名称取实时值而非索引快照。 */
    @Test
    void returnsCurrentProductSnapshot() {
        when(products.loadProductDocument("test", 10L, 1L)).thenReturn(ApiResponse.success(List.of(product(1L))));
        ProductSearchDocument result = lookup.load(10L, 1L);
        assertEquals(1L, result.productId());
        assertEquals(new BigDecimal("18.50"), result.price());
    }

    /** 商品已下架或不再属于该窗口时商品服务返回空列表，回查按约定返回 null 由调用方跳过。 */
    @Test
    void returnsNullWhenProductUnavailableOrMoved() {
        when(products.loadProductDocument("test", 10L, 2L)).thenReturn(ApiResponse.success(List.of()));
        assertNull(lookup.load(10L, 2L));
    }

    /** 下游查询失败、返回空响应或 data 为空时抛出 IllegalStateException，不用过期快照冒充实时数据。 */
    @Test
    void failsWhenProductQueryFails() {
        when(products.loadProductDocument("test", 10L, 3L)).thenReturn(null);
        assertThrows(IllegalStateException.class, () -> lookup.load(10L, 3L));

        when(products.loadProductDocument("test", 10L, 3L))
                .thenReturn(new ApiResponse<>("500", "error", null));
        assertThrows(IllegalStateException.class, () -> lookup.load(10L, 3L));
    }

    /** 返回多条记录或窗口/商品定位不匹配时抛出异常，防止串数据。 */
    @Test
    void failsWhenResultCountOrIdentityMismatch() {
        when(products.loadProductDocument("test", 10L, 1L))
                .thenReturn(ApiResponse.success(List.of(product(1L), product(1L))));
        assertThrows(IllegalStateException.class, () -> lookup.load(10L, 1L));

        when(products.loadProductDocument("test", 10L, 1L))
                .thenReturn(ApiResponse.success(List.of(product(9L))));
        assertThrows(IllegalStateException.class, () -> lookup.load(10L, 1L));
    }

    /** 构造商品服务当前可售记录，定位与给定窗口 10 一致，仅商品号可覆盖以模拟错位。 */
    private ProductSearchDocument product(Long productId) {
        return new ProductSearchDocument(productId, 2L, 10L, 20L, "食堂", "一楼", "窗口",
                "主食", "米饭", "", "", new BigDecimal("18.50"), 1, List.of());
    }
}
