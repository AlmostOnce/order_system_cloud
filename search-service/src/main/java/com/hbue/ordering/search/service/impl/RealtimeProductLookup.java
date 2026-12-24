package com.hbue.ordering.search.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.dto.ProductSearchDocument;
import com.hbue.ordering.product.api.searchclient.ProductSearchSourceClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

/**
 * 商品实时回查。
 *
 * <p>索引与向量里的商品快照都可能滞后（下架、改价、换窗口），因此最终展示的商品信息
 * 一律回查商品服务当前数据。本组件把这段逻辑集中起来，供语义检索与混合检索共用。</p>
 *
 * <p>失败语义分两种：商品已下架或范围变化时返回 {@code null}（调用方跳过该候选）；
 * 下游查询失败、返回多条或定位不匹配时抛出异常，让整个请求失败——不能用过期快照冒充
 * 实时数据。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Component
public class RealtimeProductLookup {

    /**
     * 商品快照客户端。
     */
    private final ProductSearchSourceClient products;

    /**
     * 服务间调用令牌。
     */
    private final String internalToken;

    /**
     * 创建实时回查组件。
     *
     * @param products      商品快照客户端
     * @param internalToken 服务间调用令牌
     */
    public RealtimeProductLookup(ProductSearchSourceClient products,
                                 @Value("${internal.scope.token:}") String internalToken) {
        this.products = products;
        this.internalToken = internalToken;
    }

    /**
     * 回查单个商品的当前状态。
     *
     * @param windowId  窗口编号
     * @param productId 菜品编号
     * @return 商品当前快照；已下架或不再属于该窗口时返回 {@code null}
     * @throws IllegalStateException 下游查询失败、返回多条记录或定位不匹配时抛出
     */
    public ProductSearchDocument load(Long windowId, Long productId) {
        ApiResponse<List<ProductSearchDocument>> response =
                products.loadProductDocument(internalToken, windowId, productId);
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                || response.getData() == null) {
            throw new IllegalStateException("商品实时查询失败");
        }
        if (response.getData().isEmpty()) {
            return null;
        }
        if (response.getData().size() != 1) {
            throw new IllegalStateException("商品实时查询返回多条记录");
        }
        ProductSearchDocument product = response.getData().getFirst();
        if (product == null || !Objects.equals(product.productId(), productId)
                || !Objects.equals(product.windowId(), windowId)) {
            throw new IllegalStateException("商品实时查询返回的定位信息不匹配");
        }
        return product;
    }
}
