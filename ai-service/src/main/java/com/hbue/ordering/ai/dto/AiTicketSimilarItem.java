package com.hbue.ordering.ai.dto;

/**
 * 相似工单候选向量命中项。
 *
 * <p>这里的 {@code text} 只是入库时脱敏后的问题文本，不代表当前处理人一定有权限查看。
 * support-service 必须先按操作者范围过滤，再决定向管理端返回哪些项。</p>
 *
 * @param ticketId     命中工单公开 UUID
 * @param type         工单类型编码
 * @param restaurantId 工单所属餐厅编号（用于调用方预过滤，可为空）
 * @param text         脱敏后的问题文本摘要
 * @param similarity   COSINE 相似度（0~1）
 * @author order-system
 * @date 2026-12-24
 */
public record AiTicketSimilarItem(
        String ticketId,
        String type,
        Long restaurantId,
        String text,
        double similarity) {
}
