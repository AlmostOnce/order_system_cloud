package com.hbue.ordering.order.service;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.order.feign.MerchantNotificationClient;
import com.hbue.ordering.order.model.OrderDO;
import com.hbue.ordering.product.api.client.WindowInternalClient;
import com.hbue.ordering.user.api.client.UserScopeInternalClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.List;

/**
 * 商家待办通知投递器。
 *
 * <p>只发布"有事要处理"的信号，落库、幂等与实时推送交给通知服务；收件人由
 * user-service 按档口管理范围给出，本类不自行推导权限。通知属于最终一致环节：
 * 任何远程失败都只记日志，绝不回滚或改变已经发生的订单/退款事实。</p>
 *
 * @author order-system
 * @date 2026-12-07
 */
@Service
public class MerchantNotificationPublisher {

    /** 只记录故障定位信息，不记录令牌与完整订单内容。 */
    private static final Logger log = LoggerFactory.getLogger(MerchantNotificationPublisher.class);

    /** 成功响应码。 */
    private static final String SUCCESS = "COMMON_000";

    /** 新订单事件种类。 */
    private static final String NEW_ORDER = "NEW_ORDER";

    /** 退款待审批事件种类。 */
    private static final String REFUND_PENDING = "REFUND_PENDING";

    private final WindowInternalClient windows;
    private final UserScopeInternalClient users;
    private final MerchantNotificationClient notifications;
    private final String token;

    /**
     * 创建商家待办通知投递器。
     *
     * @param windows       档口内部查询客户端
     * @param users         用户范围内部查询客户端
     * @param notifications 通知服务内部客户端
     * @param token         服务间共享密钥
     */
    public MerchantNotificationPublisher(
            WindowInternalClient windows,
            UserScopeInternalClient users,
            MerchantNotificationClient notifications,
            @Value("${internal.scope.token:}") String token
    ) {
        this.windows = windows;
        this.users = users;
        this.notifications = notifications;
        this.token = token;
    }

    /** 订单支付成功后提示商家接单；金额取实付，无实付时退回订单总额。 */
    public void newOrder(OrderDO order) {
        if (order == null) return;
        BigDecimal amount = order.getPayableAmount() == null ? order.getTotalAmount() : order.getPayableAmount();
        publish(order, NEW_ORDER, amount);
    }

    /**
     * 产生待商家审批的退款申请时提示商家；自动同意的未接单退款不调用本方法。
     *
     * <p>金额必须用本次退款单金额：系统支持部分退款，整单实付会误导审批人。</p>
     *
     * @param order  订单快照，仅用于解析档口与订单号
     * @param amount 本次退款申请金额
     */
    public void refundPending(OrderDO order, BigDecimal amount) {
        publish(order, REFUND_PENDING, amount);
    }

    /** 有事务时提交后再发，避免订单回滚后仍收到通知；无事务时立即发送。 */
    private void publish(OrderDO order, String kind, BigDecimal amount) {
        if (order.getWindowId() == null || order.getWindowId() <= 0) return;
        Runnable task = () -> send(order, kind, amount);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    /** 解析档口 → 所属餐厅 → 收件人，逐人投递；任一远程失败都只跳过通知。 */
    private void send(OrderDO order, String kind, BigDecimal amount) {
        try {
            ApiResponse<com.hbue.ordering.product.api.vo.WindowInfoVO> windowResponse =
                    windows.getWindow(order.getWindowId(), token);
            if (!succeeded(windowResponse) || windowResponse.getData() == null
                    || windowResponse.getData().getRestaurantId() == null) return;
            var window = windowResponse.getData();

            ApiResponse<List<Long>> recipientResponse =
                    users.managersByWindow(order.getWindowId(), window.getRestaurantId(), token);
            if (!succeeded(recipientResponse) || recipientResponse.getData() == null) return;
            List<Long> recipients = recipientResponse.getData();
            if (recipients.isEmpty()) return;

            String eventId = "order:" + order.getOrderNo() + ":" + kind;
            for (Long recipient : recipients) {
                if (recipient == null || recipient <= 0) continue;
                try {
                    ApiResponse<Void> response = notifications.send(token,
                            new MerchantNotificationClient.Request(
                                    recipient, eventId, kind, order.getOrderNo(), amount,
                                    window.getWindowName()));
                    if (!succeeded(response)) {
                        // HTTP 成功但业务码失败时同样只记录，不把订单流程改判为失败。
                        log.warn("商家待办通知未被接收，orderNo={}，recipientId={}",
                                order.getOrderNo(), recipient);
                    }
                } catch (RuntimeException error) {
                    // 单个收件人失败不影响其他收件人，也不影响订单本身。
                    log.warn("商家待办通知投递失败，orderNo={}", order.getOrderNo(), error);
                }
            }
        } catch (RuntimeException error) {
            log.warn("商家待办通知收件人解析失败，orderNo={}", order.getOrderNo(), error);
        }
    }

    /** 只有明确成功的响应才继续；降级返回的服务不可用不能被当成"没有收件人"。 */
    private boolean succeeded(ApiResponse<?> response) {
        return response != null && SUCCESS.equals(response.getCode());
    }
}
