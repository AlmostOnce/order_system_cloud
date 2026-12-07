package com.hbue.ordering.order.feign;

import com.hbue.ordering.common.response.ApiResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

import java.math.BigDecimal;

/**
 * 商家待办通知内部客户端。
 *
 * <p>通知是订单事实之外的最终一致环节：订单或退款已经落库后才调用，失败只记日志，
 * 不回滚已经发生的业务事实，也不把成功状态改写为失败。</p>
 *
 * @author order-system
 * @date 2026-12-07
 */
@FeignClient(name = "notification-service", contextId = "orderMerchantNotification")
public interface MerchantNotificationClient {

    /**
     * 商家待办通知的最小请求字段。
     *
     * @param recipientId 商家用户编号
     * @param eventId     稳定事件标识，与收件人共同决定幂等
     * @param kind        NEW_ORDER / REFUND_PENDING
     * @param orderNo     公开订单号
     * @param amount      订单实付或退款金额
     * @param windowName  档口名称，仅用于正文
     */
    record Request(
            Long recipientId,
            String eventId,
            String kind,
            String orderNo,
            BigDecimal amount,
            String windowName
    ) {
    }

    /**
     * 写入一条商家待办站内信。
     *
     * @param internalToken 服务间共享密钥
     * @param request       收件人与订单摘要
     * @return 统一响应
     */
    @PostMapping("/internal/notifications/merchant")
    ApiResponse<Void> send(
            @RequestHeader("X-Internal-Token") String internalToken,
            @RequestBody Request request
    );
}
