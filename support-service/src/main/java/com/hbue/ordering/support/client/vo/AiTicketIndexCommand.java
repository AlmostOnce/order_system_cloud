package com.hbue.ordering.support.client.vo;

/**
 * 调 ai-service 工单索引接口的请求体（已脱敏文本）。
 *
 * @param ticketId     工单公开 UUID
 * @param sourceId     工单内部数字主键
 * @param windowId     窗口编号，可空
 * @param type         DINING / SOFTWARE
 * @param restaurantId 餐厅编号，可空
 * @param text         已脱敏的问题文本
 */
public record AiTicketIndexCommand(String ticketId, Long sourceId, Long windowId,
                                   String type, Long restaurantId, String text) {
}
