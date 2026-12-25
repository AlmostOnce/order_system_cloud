package com.hbue.ordering.support.client.vo;

/**
 * ai-service 返回的相似工单向量候选（未经操作者餐厅范围过滤）。
 *
 * @param ticketId     候选工单公开 UUID
 * @param type         工单类型
 * @param restaurantId 候选所属餐厅编号
 * @param text         脱敏问题文本摘要
 * @param similarity   相似度得分
 */
public record AiTicketSimilarHit(String ticketId, String type, Long restaurantId,
                                 String text, double similarity) {
}
