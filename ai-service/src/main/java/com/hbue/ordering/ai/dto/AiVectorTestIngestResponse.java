package com.hbue.ordering.ai.dto;

/**
 * 单条测试向量入库结果。
 *
 * <p>返回服务端实际生成的文档主键、生效的集合/模型/维度与内容哈希，便于调用方确认
 * 入库落在正确的集合与模型上。成功返回即表示 embedding 调用与 Milvus 写入均已完成，
 * 并已在 {@code ai_vector_document} 登记表留下记录。</p>
 *
 * @param collectionName     写入的 Milvus 集合名
 * @param docId              Milvus 文档主键，形如 {@code t:<32 位十六进制>}
 * @param sourceType         文档来源类型，固定为 {@code test_ingest}
 * @param embeddingModel     本次使用的 embedding 模型名
 * @param embeddingDimension 向量维度
 * @param schemaVersion      向量文本与 metadata 结构版本
 * @param contentHash        向量化文本的 SHA-256 十六进制摘要
 * @param contentLength      实际送入 embedding 的文本字符数（按 Unicode 码点）
 * @param durationMs         本次入库总耗时（毫秒）
 * @author order-system
 * @date 2026-12-17
 */
public record AiVectorTestIngestResponse(
        String collectionName,
        String docId,
        String sourceType,
        String embeddingModel,
        int embeddingDimension,
        String schemaVersion,
        String contentHash,
        int contentLength,
        long durationMs
) {
}
