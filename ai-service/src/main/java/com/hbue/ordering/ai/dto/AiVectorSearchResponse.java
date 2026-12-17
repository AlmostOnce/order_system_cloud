package com.hbue.ordering.ai.dto;

import java.util.List;

/**
 * 菜单语义检索响应。
 *
 * <p>回显实际生效的 topK 与相似度阈值，便于调用方确认默认配置是否被应用；命中列表
 * 按相似度从高到低返回，可能为空列表（没有达到阈值的菜品）。</p>
 *
 * @param query         去掉首尾空白后的查询词
 * @param topK          实际生效的返回条数上限
 * @param minSimilarity 实际生效的最低相似度阈值
 * @param hits          命中的菜品向量列表，按相似度降序
 * @author order-system
 * @date 2026-12-17
 */
public record AiVectorSearchResponse(
        String query,
        int topK,
        double minSimilarity,
        List<AiVectorSearchHit> hits
) {
}
