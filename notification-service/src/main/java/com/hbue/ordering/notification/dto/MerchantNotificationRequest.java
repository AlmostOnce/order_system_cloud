package com.hbue.ordering.notification.dto;

import java.math.BigDecimal;

/**
 * 商家待办通知的内部请求。
 *
 * <p>由订单服务在订单事实已提交后发送：事件标识由订单号与事件种类派生，
 * 跨服务重试只会产生一条通知。正文由通知服务统一生成，调用方不拼接用户可见文案。</p>
 *
 * @param recipientId 商家用户内部编号
 * @param eventId     稳定的来源事件标识，与收件人共同构成幂等键
 * @param kind        事件种类：NEW_ORDER / REFUND_PENDING
 * @param orderNo     公开订单号，供消息中心跳转与正文展示
 * @param amount      订单实付或退款金额，可为空
 * @param windowName  档口名称，可为空；为空时正文只提订单号
 * @author order-system
 * @date 2026-12-07
 */
public record MerchantNotificationRequest(
        Long recipientId,
        String eventId,
        String kind,
        String orderNo,
        BigDecimal amount,
        String windowName
) {
}
