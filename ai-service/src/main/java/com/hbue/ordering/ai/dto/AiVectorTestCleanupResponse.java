package com.hbue.ordering.ai.dto;

/**
 * 测试向量清理结果。
 *
 * <p>只清理来源类型为 {@code test_ingest} 的文档，不触碰真实菜单向量。返回实际删除的
 * 文档数量，便于管理端确认清理是否生效；删除顺序为先删 Milvus 向量、再删登记行，
 * 避免丢失主键后无法定位残留向量。</p>
 *
 * @param collectionName  执行清理的 Milvus 集合名
 * @param deletedDocuments 实际删除的测试文档数量
 * @param durationMs      清理耗时（毫秒）
 * @author order-system
 * @date 2026-12-18
 */
public record AiVectorTestCleanupResponse(
        String collectionName,
        int deletedDocuments,
        long durationMs
) {
}
