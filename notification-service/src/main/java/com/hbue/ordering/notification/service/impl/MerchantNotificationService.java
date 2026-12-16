package com.hbue.ordering.notification.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.notification.dto.MerchantNotificationRequest;
import com.hbue.ordering.notification.dto.NotificationDraft;
import com.hbue.ordering.notification.model.NotificationCategory;
import com.hbue.ordering.notification.service.SystemNotificationWriter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Set;

/**
 * 商家待办站内信落库服务。
 *
 * <p>与学生订单通知完全分开：使用独立的通知类型与偏好分类 {@code MERCHANT}，
 * 收件人由调用方按档口管理范围给出，本服务不再推导权限。落库、幂等、偏好判断与
 * 事务提交后的实时提示全部复用 {@link SystemNotificationWriter}，因此 WebSocket
 * 不需要新增帧类型——商家客户端收到的仍是 {@code notification.changed}。</p>
 *
 * @author order-system
 * @date 2026-12-07
 */
@Service
public class MerchantNotificationService {

    /** 新订单待接单的通知类型。 */
    public static final String NEW_ORDER_TYPE = "MERCHANT_ORDER_NEW";

    /** 退款申请待审批的通知类型。 */
    public static final String REFUND_PENDING_TYPE = "MERCHANT_REFUND_PENDING";

    /** 消息中心跳转用的业务类型。 */
    private static final String BIZ_TYPE = "MERCHANT_ORDER";

    /** 支持的事件种类。 */
    private static final Set<String> KINDS = Set.of("NEW_ORDER", "REFUND_PENDING");

    /** 正文中的档口名上限，避免超长档口名挤掉订单号。 */
    private static final int MAX_WINDOW_NAME = 30;

    /** 站内信统一写入器。 */
    private final SystemNotificationWriter writer;

    /**
     * 创建商家待办通知服务。
     *
     * @param writer 站内信统一写入器
     */
    public MerchantNotificationService(SystemNotificationWriter writer) {
        this.writer = writer;
    }

    /**
     * 幂等写入一条商家待办通知。
     *
     * @param request 内部请求；事件种类必须是 NEW_ORDER 或 REFUND_PENDING
     */
    @Transactional
    public void send(MerchantNotificationRequest request) {
        if (request == null || request.recipientId() == null || request.recipientId() <= 0) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "商家通知收件人无效");
        }
        if (request.eventId() == null || request.eventId().isBlank() || request.eventId().length() > 128) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "商家通知事件标识无效");
        }
        if (!KINDS.contains(request.kind())) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "商家通知事件种类无效");
        }
        if (request.orderNo() == null || request.orderNo().isBlank()) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "商家通知订单号无效");
        }

        String title = "NEW_ORDER".equals(request.kind()) ? "新订单待接单" : "退款申请待审批";
        String content = content(request);
        writer.write(new NotificationDraft(
                request.recipientId(),
                request.eventId(),
                "NEW_ORDER".equals(request.kind()) ? NEW_ORDER_TYPE : REFUND_PENDING_TYPE,
                title,
                content,
                title,
                "您有一条订单待处理，请前往工作台查看。",
                BIZ_TYPE,
                request.orderNo(),
                NotificationCategory.MERCHANT
        ));
    }

    /** 按事件种类生成正文；档口名与金额都是可选信息，缺失时不影响通知可读性。 */
    private String content(MerchantNotificationRequest request) {
        String window = request.windowName() == null ? "" : request.windowName().trim();
        if (window.length() > MAX_WINDOW_NAME) window = window.substring(0, MAX_WINDOW_NAME) + "…";
        String prefix = window.isEmpty() ? "" : "档口「" + window + "」";
        String amount = request.amount() == null ? "" : "，金额 ¥" + money(request.amount());
        if ("NEW_ORDER".equals(request.kind())) {
            return prefix + "有新订单 " + request.orderNo() + amount + "，请尽快接单。";
        }
        return prefix + "订单 " + request.orderNo() + " 有新的退款申请" + amount + "，请尽快审批。";
    }

    /** 金额统一两位小数，不做本地币种换算。 */
    private String money(BigDecimal value) {
        return value.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }
}
