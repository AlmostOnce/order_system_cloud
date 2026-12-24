package com.hbue.ordering.search.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.dto.ProductSearchDocument;
import com.hbue.ordering.search.client.AiMenuVectorClient;
import com.hbue.ordering.search.vo.ProductSearchResultVO;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 语义菜品搜索。向量仅提供候选顺序和定位信息，每个候选均回查商品主数据。
 * 商品已下架、窗口或餐厅停用时，商品接口返回空列表，该候选不进入结果。
 *
 * <p>实时回查统一由 {@link RealtimeProductLookup} 完成，混合检索复用同一份回查口径，
 * 避免两条链路的「实时」标准出现差异。</p>
 */
@Service
public class SemanticProductSearchService {
    private final AiMenuVectorClient vectors;
    private final RealtimeProductLookup lookup;

    /**
     * 注入向量候选客户端与商品实时回查组件。
     *
     * @param vectors 向量候选客户端
     * @param lookup  商品实时回查组件
     */
    public SemanticProductSearchService(AiMenuVectorClient vectors, RealtimeProductLookup lookup) {
        this.vectors = vectors;
        this.lookup = lookup;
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
            // 查询失败向上抛出，避免用过期快照冒充实时商品；已下架返回空并跳过。
            ProductSearchDocument product = lookup.load(candidate.windowId(), candidate.productId());
            if (product == null) continue;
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
