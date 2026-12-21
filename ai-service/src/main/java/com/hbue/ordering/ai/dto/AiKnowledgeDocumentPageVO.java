package com.hbue.ordering.ai.dto;

import java.util.List;

/**
 * 管理端知识文档分页结果。
 *
 * @param items 当前页文档
 * @param total 符合条件的总数
 * @param page 当前页码，从 1 开始
 * @param size 每页条数
 * @author order-system
 * @date 2026-12-21
 */
public record AiKnowledgeDocumentPageVO(List<AiKnowledgeDocumentVO> items, long total, int page, int size) {
}
