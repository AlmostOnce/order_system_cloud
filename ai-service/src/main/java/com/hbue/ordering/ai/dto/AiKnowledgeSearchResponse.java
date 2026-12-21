package com.hbue.ordering.ai.dto;

import java.util.List;

/**
 * 知识库检索响应。
 *
 * <p>{@code hits} 只包含当前启用且索引版本一致的片段；已停用、已删除或索引未完成的
 * 文档不会出现在结果中。片段用于规则说明，原件由前端凭 {@code fileKey} 单独下载。</p>
 *
 * @param query 本次查询词
 * @param hits 按相似度降序排列的命中片段，可能为空
 * @author order-system
 * @date 2026-12-21
 */
public record AiKnowledgeSearchResponse(String query, List<AiKnowledgeSearchHit> hits) {
}
