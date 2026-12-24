package com.hbue.ordering.notification.dto;

/**
 * 清空某顾客 AI 展示对话历史的内部请求。
 *
 * <p>由 AI 服务在清理自身会话与投递账本后调用，只携带顾客内部编号；
 * 通知侧按「同一顾客只保留一个 AI 会话」定位并删除展示会话、消息与事件。</p>
 *
 * @param customerId 归属顾客内部编号
 * @author order-system
 * @date 2026-12-24
 */
public record AiHistoryClearRequest(long customerId) {
}
