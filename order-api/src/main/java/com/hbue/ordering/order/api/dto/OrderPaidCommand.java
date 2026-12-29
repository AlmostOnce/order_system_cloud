package com.hbue.ordering.order.api.dto;

import java.time.LocalDateTime;

/**
 * 支付服务通知订单服务支付已确认的内部命令。
 *
 * <p>除支付成功时间外，还携带支付服务持久化的渠道编码快照（如 BALANCE、MOCK）。
 * 渠道只用于经营统计的渠道分布，不参与订单状态判断；字段允许为空以兼容尚未升级的
 * 支付服务调用方，订单服务首次支付 CAS 成功时写入，后续回调不会改写。</p>
 *
 * @param paidAt      支付服务 payments.success_time 中已持久化的真实成功时间；不得使用客户端时间或订单更新时间替代
 * @param channelCode 支付渠道编码快照，可为空；非空时长度不超过 32
 */
public record OrderPaidCommand(LocalDateTime paidAt, String channelCode) {

    /**
     * 兼容旧调用方的单参数构造：未提供渠道时按未知渠道处理。
     *
     * @param paidAt 支付成功时间
     */
    public OrderPaidCommand(LocalDateTime paidAt) {
        this(paidAt, null);
    }
}
