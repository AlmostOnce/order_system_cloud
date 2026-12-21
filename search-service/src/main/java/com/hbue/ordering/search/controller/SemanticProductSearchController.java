package com.hbue.ordering.search.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.search.client.AiMenuVectorClient;
import com.hbue.ordering.search.service.impl.SemanticProductSearchService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 学生语义菜品搜索入口，返回实时商品信息及候选相似度。
 */
@Validated
@RestController
public class SemanticProductSearchController {
    private final SemanticProductSearchService search;

    /** 注入语义搜索与商品回查服务。 */
    public SemanticProductSearchController(SemanticProductSearchService search) {
        this.search = search;
    }

    /**
     * 按自然语言查询菜品。下架候选不展示，商品查询失败时请求失败。
     *
     * @param authorization 当前请求令牌，供 AI 服务执行同一次查询
     * @param query 自然语言搜索词
     * @param topK 最大候选数量，回查后结果可能少于该数量
     * @param windowId 可选档口范围
     * @param restaurantId 可选餐厅范围
     * @param categoryId 可选分类范围
     * @return 按候选顺序排列的实时商品
     */
    @GetMapping("/search/products/semantic")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ApiResponse<List<SemanticProductSearchService.Hit>> search(
            @RequestHeader("Authorization") String authorization,
            @RequestParam("q") @NotBlank @Size(max = 80) String query,
            @RequestParam(value = "topK", defaultValue = "8") @Min(1) @Max(20) int topK,
            @RequestParam(value = "windowId", required = false) @Min(1) Long windowId,
            @RequestParam(value = "restaurantId", required = false) @Min(1) Long restaurantId,
            @RequestParam(value = "categoryId", required = false) @Min(1) Long categoryId) {
        return ApiResponse.success(search.search(authorization,
                new AiMenuVectorClient.Query(query, topK, windowId, restaurantId, categoryId)));
    }
}
