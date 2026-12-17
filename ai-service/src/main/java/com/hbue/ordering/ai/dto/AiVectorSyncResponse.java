package com.hbue.ordering.ai.dto;

/**
 * 菜单向量同步结果摘要。
 *
 * <p>同步是差量对账：{@code totalDocuments} 是本次商品快照中的有效菜品数，
 * {@code indexedDocuments} 是本次实际调用 embedding 并成功写入 Milvus 的文档数（含
 * 新增与重建），{@code skippedDocuments} 是内容哈希、模型、维度、结构版本都一致
 * 而跳过的文档数，{@code removedDocuments} 是已从商品快照消失并从 Milvus 删除的
 * 文档数。正常情况下满足 total = indexed + skipped。</p>
 *
 * @param collectionName    本次写入的 Milvus 集合名
 * @param embeddingModel    本次使用的 embedding 模型名
 * @param embeddingDimension 向量维度
 * @param schemaVersion     本次向量文本与元数据结构版本
 * @param force             是否强制重建全部文档
 * @param totalDocuments    商品快照中的有效菜品文档总数
 * @param indexedDocuments  本次成功写入/重建的文档数
 * @param skippedDocuments  因配置与内容未变化而跳过的文档数
 * @param removedDocuments  本次从向量库移除的过期文档数
 * @param durationMs        同步总耗时（毫秒）
 * @author order-system
 * @date 2026-12-17
 */
public record AiVectorSyncResponse(
        String collectionName,
        String embeddingModel,
        int embeddingDimension,
        String schemaVersion,
        boolean force,
        int totalDocuments,
        int indexedDocuments,
        int skippedDocuments,
        int removedDocuments,
        long durationMs
) {
}
