package com.hbue.ordering.support.client.vo;

/**
 * 调 ai-service 相似工单召回接口的请求体。
 *
 * @param text            脱敏问题文本
 * @param type            工单类型 DINING / SOFTWARE
 * @param excludeTicketId 排除的当前工单 UUID
 * @param topK            期望相似工单条数
 * @param minSimilarity   最低相似度，空表示用服务端默认
 */
public record AiTicketSimilarQuery(String text, String type, String excludeTicketId,
                                   Integer topK, Double minSimilarity) {
}
