package com.hbue.ordering.ai.dto;

/**
 * 工单向量索引结果。
 *
 * @param changed 本次是否实际重算了向量；内容哈希、模型、维度与结构版本未变时为 false（幂等跳过）
 * @param docId   Milvus 文档主键（即工单公开 UUID）
 * @author order-system
 * @date 2026-12-24
 */
public record AiTicketIndexResponse(boolean changed, String docId) {
}
