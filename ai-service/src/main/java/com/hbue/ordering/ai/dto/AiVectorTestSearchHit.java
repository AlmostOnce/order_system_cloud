package com.hbue.ordering.ai.dto;

/**
 * 单条测试向量检索命中结果。
 *
 * <p>只包含测试文档自身的信息，不映射菜品业务字段；命中的 {@code text} 是写入时
 * 实际送入 embedding 的文本，{@code score} 为 COSINE 相似度，越大越相似。</p>
 *
 * @param docId       Milvus 文档主键，形如 {@code t:<32 位十六进制>}
 * @param title       测试文档标题，可能为空
 * @param text        写入时实际向量化的文本（含标题与内容字段拼接）
 * @param contentHash 写入时记录的 SHA-256 内容摘要，便于和入库响应核对
 * @param score       COSINE 相似度分数，由 Spring AI 注入
 * @author order-system
 * @date 2026-12-17
 */
public record AiVectorTestSearchHit(
        String docId,
        String title,
        String text,
        String contentHash,
        Double score
) {
}
