package com.hbue.ordering.search.client;

import com.hbue.ordering.common.response.ApiResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.List;

/**
 * 菜单向量候选客户端。仅消费来源和商品定位信息，商品名称、价格及可售状态由商品服务实时读取。
 */
@FeignClient(name = "ai-service", contextId = "searchAiMenuVectorClient")
public interface AiMenuVectorClient {
    /** 将查询交给 AI 服务，返回按相似度排列的候选。调用失败时由上层返回失败。 */
    @PostMapping("/ai/vectors/menu/search")
    ApiResponse<HitPage> search(@RequestHeader("Authorization") String authorization, @RequestBody Query query);

    /** 查询词与可选范围，topK 限制后续实时回查数量。 */
    record Query(String query, int topK, Long windowId, Long restaurantId, Long categoryId) {}

    /** 只读取命中列表，忽略响应中的其他统计字段。 */
    record HitPage(List<Hit> hits) {}

    /** 向量候选定位字段，快照字段不参与最终结果构造。 */
    record Hit(String sourceType, Long productId, Long windowId, Double score) {}
}
