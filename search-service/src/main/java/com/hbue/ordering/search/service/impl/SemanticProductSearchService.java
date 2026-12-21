package com.hbue.ordering.search.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.dto.ProductSearchDocument;
import com.hbue.ordering.product.api.searchclient.ProductSearchSourceClient;
import com.hbue.ordering.search.client.AiMenuVectorClient;
import com.hbue.ordering.search.vo.ProductSearchResultVO;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 语义菜品搜索。向量仅提供候选顺序和定位信息，每个候选均回查商品主数据。
 * 商品已下架、窗口或餐厅停用时，商品接口返回空列表，该候选不进入结果。
 */
@Service
public class SemanticProductSearchService {
    private final AiMenuVectorClient vectors;
    private final ProductSearchSourceClient products;
    private final String internalToken;

    /** 注入向量候选与商品实时查询客户端，内部调用沿用现有商品搜索契约。 */
    public SemanticProductSearchService(AiMenuVectorClient vectors, ProductSearchSourceClient products,
                                        @Value("${internal.scope.token:}") String internalToken) {
        this.vectors = vectors;
        this.products = products;
        this.internalToken = internalToken;
    }

    /**
     * 获取语义候选并逐条读取当前可售商品，保留候选排序。
     *
     * @param authorization 当前请求的令牌，透传给 AI 搜索接口
     * @param query 搜索词、候选数量及可选范围
     * @return 实时商品及其相似度，失效或范围变化的候选被丢弃
     */
    public List<Hit> search(String authorization, AiMenuVectorClient.Query query) {
        if (query.topK() < 1 || query.topK() > 20) throw new IllegalArgumentException("候选数量必须在 1~20 之间");
        var response = vectors.search(authorization, query);
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                || response.getData() == null || response.getData().hits() == null) {
            throw new IllegalStateException("AI 服务未返回有效候选");
        }
        List<Hit> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        // 限制处理数量，避免下游异常响应放大商品服务调用量。
        for (var candidate : response.getData().hits().stream().limit(query.topK()).toList()) {
            if (candidate == null || !"menu_product".equals(candidate.sourceType())
                    || candidate.productId() == null || candidate.productId() <= 0
                    || candidate.windowId() == null || candidate.windowId() <= 0) continue;
            if (!seen.add(candidate.windowId() + ":" + candidate.productId())) continue;
            var current = products.loadProductDocument(internalToken, candidate.windowId(), candidate.productId());
            // 查询失败向上抛出，避免用过期快照冒充实时商品。
            if (current == null || !CommonErrorCode.SUCCESS.code().equals(current.getCode())
                    || current.getData() == null) throw new IllegalStateException("商品实时查询失败");
            if (current.getData().isEmpty()) continue;
            if (current.getData().size() != 1) throw new IllegalStateException("商品实时查询返回多条记录");
            ProductSearchDocument product = current.getData().getFirst();
            if (product == null || !Objects.equals(product.productId(), candidate.productId())
                    || !Objects.equals(product.windowId(), candidate.windowId())) {
                throw new IllegalStateException("商品实时查询返回的定位信息不匹配");
            }
            // 向量中的过滤字段可能过期，按商品当前所属范围再次过滤。
            if (query.windowId() != null && !query.windowId().equals(product.windowId())
                    || query.restaurantId() != null && !query.restaurantId().equals(product.restaurantId())
                    || query.categoryId() != null && !query.categoryId().equals(product.categoryId())) continue;
            result.add(new Hit(new ProductSearchResultVO(product.productId(), product.windowId(),
                    product.restaurantId(), product.restaurantName(), product.restaurantLocation(),
                    product.windowName(), product.categoryName(), product.productName(),
                    product.description(), product.imageUrl(), product.price()), candidate.score()));
        }
        return List.copyOf(result);
    }

    /** 实时商品展示字段与向量相似度。 */
    public record Hit(ProductSearchResultVO product, Double score) {}
}
