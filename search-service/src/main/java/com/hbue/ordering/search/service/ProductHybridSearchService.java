package com.hbue.ordering.search.service;

import com.hbue.ordering.product.api.dto.SearchContextTurn;
import com.hbue.ordering.search.vo.ProductSearchPageVO;

import java.util.List;

/**
 * 语义混合检索业务边界。
 *
 * <p>在既有关键词检索之上叠加可选的查询理解与向量召回：自然语言查询先解析为结构化
 * 意图用于过滤，关键词与向量两路候选经 RRF 融合后分页，并对返回的菜品做实时回查。</p>
 *
 * <p>各阶段都可独立降级：查询理解失败退回原句关键词检索，向量路失败只返回关键词结果，
 * 实时回查失败则整个请求失败（不拿过期快照冒充实时数据）。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
public interface ProductHybridSearchService {

    /**
     * 执行一次可能包含语义增强的搜索。
     *
     * @param keyword        关键词，可为空
     * @param naturalQuery   自然语言查询，可为空
     * @param restaurantId   餐厅范围，可为空
     * @param windowId       窗口范围，可为空
     * @param categoryId     分类范围，可为空
     * @param page           页码，从 1 开始
     * @param size           每页条数
     * @param authorization  当前请求的 Authorization 头原文；为空时无法调用 AI 服务
     * @return 搜索分页结果
     */
    ProductSearchPageVO search(String keyword, String naturalQuery, Long restaurantId, Long windowId,
                                Long categoryId, int page, int size, String authorization);

    /**
     * 带多轮上下文的混合搜索：本轮追问与最近历史查询合并意图后召回。
     *
     * @param keyword        显式关键词，可为空
     * @param naturalQuery   本轮自然语言追问，可为空
     * @param restaurantId   餐厅范围，可为空
     * @param windowId       显式窗口范围，可为空
     * @param categoryId     显式分类范围，可为空
     * @param page           页码，从 1 开始
     * @param size           每页条数
     * @param authorization  当前请求的 Authorization 头原文
     * @param context        最近多轮搜索上下文（最多 3 轮），可为空
     * @return 搜索分页结果
     */
    default ProductSearchPageVO search(String keyword, String naturalQuery, Long restaurantId, Long windowId,
                                       Long categoryId, int page, int size, String authorization,
                                       List<SearchContextTurn> context) {
        return search(keyword, naturalQuery, restaurantId, windowId, categoryId, page, size, authorization);
    }
}
