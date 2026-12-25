package com.hbue.ordering.support.client.vo;

/**
 * ai-service 工单索引结果。
 *
 * @param changed 是否重算了向量
 * @param docId   Milvus 文档主键
 */
public record AiTicketIndexResult(boolean changed, String docId) {
}
