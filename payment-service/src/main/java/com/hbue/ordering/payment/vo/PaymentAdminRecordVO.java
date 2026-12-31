package com.hbue.ordering.payment.vo;

import com.hbue.ordering.payment.model.PaymentDO;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 管理端支付单只读视图。
 *
 * <p>用于退款核对与掉单排障：同一订单可能因换渠道或重试产生多笔支付单，
 * 因此按订单返回全部支付单而不是最后一笔。</p>
 *
 * <p>刻意不包含 {@code userId}：管理端核对支付事实只需要渠道、金额、状态与回调次数，
 * 付款人属于学生个人信息，不应出现在管理端只读视图里。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Data
@Builder
public class PaymentAdminRecordVO {

    /** 支付单 ID。 */
    private Long paymentId;

    /** 业务支付单号。 */
    private String paymentNo;

    /** 订单 ID。 */
    private Long orderId;

    /** 订单号快照。 */
    private String orderNo;

    /** 支付渠道标识：MOCK 模拟渠道、BALANCE 余额渠道。 */
    private String channelCode;

    /** 应付金额（创建支付单时的订单快照）。 */
    private BigDecimal amount;

    /** 实收金额；尚未回调成功时为空。 */
    private BigDecimal paidAmount;

    /** 支付单状态：CREATED 进行中、SUCCESS 成功、FAILED 失败、CLOSED 已关闭。 */
    private String status;

    /** 渠道交易号；尚未产生时为空。 */
    private String channelTradeNo;

    /** 支付成功时间；未成功时为空。 */
    private LocalDateTime successTime;

    /** 创建时间。 */
    private LocalDateTime createdAt;

    /** 累计收到回调次数；用于观察渠道重放与异常回调。 */
    private Integer notifyCount;

    /** 失败原因或异常备注；无异常时为空。 */
    private String failReason;

    /**
     * 从支付单持久化对象构建管理端只读视图。
     *
     * @param paymentDO 支付单持久化对象
     * @return 管理端支付单视图
     */
    public static PaymentAdminRecordVO from(PaymentDO paymentDO) {
        return PaymentAdminRecordVO.builder()
                .paymentId(paymentDO.getPaymentId())
                .paymentNo(paymentDO.getPaymentNo())
                .orderId(paymentDO.getOrderId())
                .orderNo(paymentDO.getOrderNo())
                .channelCode(paymentDO.getChannelCode())
                .amount(paymentDO.getAmount())
                .paidAmount(paymentDO.getPaidAmount())
                .status(paymentDO.getStatus())
                .channelTradeNo(paymentDO.getChannelTradeNo())
                .successTime(paymentDO.getSuccessTime())
                .createdAt(paymentDO.getCreatedAt())
                .notifyCount(paymentDO.getNotifyCount())
                .failReason(paymentDO.getFailReason())
                .build();
    }
}
