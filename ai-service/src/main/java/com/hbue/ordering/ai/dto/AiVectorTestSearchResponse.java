package com.hbue.ordering.ai.dto;

import java.util.List;

/**
 * 测试向量检索响应。
 *
 * <p>回显生效的查询词、topK 与相似度阈值，并返回按相似度降序排列的测试文档命中；
 * 没有命中时 {@code hits} 为空列表。</p>
 *
 * @param query         去掉首尾空白后的查询词
 * @param topK          实际生效的返回条数上限
 * @param minSimilarity 实际生效的最低相似度阈值
 * @param hits          命中的测试文档列表，按相似度降序
 * @author order-system
 * @date 2026-12-17
 */
public record AiVectorTestSearchResponse(
        String query,
        int topK,
        double minSimilarity,
        List<AiVectorTestSearchHit> hits
) {
}
