package com.hbue.ordering.order.service;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.order.feign.MerchantNotificationClient;
import com.hbue.ordering.order.model.OrderDO;
import com.hbue.ordering.product.api.client.WindowInternalClient;
import com.hbue.ordering.product.api.vo.WindowInfoVO;
import com.hbue.ordering.user.api.client.UserScopeInternalClient;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 商家待办通知投递约定。
 *
 * <p>收件人解析失败不能降级成"没有收件人"后继续伪造成功；单笔投递失败也不能
 * 影响其他收件人。事件标识必须稳定，通知服务据此去重。</p>
 */
class MerchantNotificationPublisherTest {

    @Test
    void shouldFanOutStableEventToEveryManager() {
        var windows = mock(WindowInternalClient.class);
        var users = mock(UserScopeInternalClient.class);
        var notifications = mock(MerchantNotificationClient.class);
        when(windows.getWindow(7L, "token")).thenReturn(ApiResponse.success(window()));
        when(users.managersByWindow(7L, 3L, "token"))
                .thenReturn(ApiResponse.success(List.of(11L, 12L)));

        new MerchantNotificationPublisher(windows, users, notifications, "token").newOrder(order());

        ArgumentCaptor<MerchantNotificationClient.Request> request =
                ArgumentCaptor.forClass(MerchantNotificationClient.Request.class);
        verify(notifications, times(2)).send(eq("token"), request.capture());
        assertEquals("NEW_ORDER", request.getAllValues().get(0).kind());
        assertEquals("order:SO-1:NEW_ORDER", request.getAllValues().get(0).eventId());
        assertEquals(new BigDecimal("28.50"), request.getAllValues().get(0).amount());
        assertEquals(11L, request.getAllValues().get(0).recipientId());
        assertEquals(12L, request.getAllValues().get(1).recipientId());
    }

    @Test
    void shouldSkipWhenRecipientLookupFails() {
        var windows = mock(WindowInternalClient.class);
        var users = mock(UserScopeInternalClient.class);
        var notifications = mock(MerchantNotificationClient.class);
        when(windows.getWindow(7L, "token")).thenReturn(ApiResponse.success(window()));
        when(users.managersByWindow(7L, 3L, "token"))
                .thenReturn(ApiResponse.failure(CommonErrorCode.SERVICE_UNAVAILABLE, "用户服务暂时不可用"));

        new MerchantNotificationPublisher(windows, users, notifications, "token").newOrder(order());

        verifyNoInteractions(notifications);
    }

    @Test
    void shouldUseRefundAmountForRefundEvent() {
        var windows = mock(WindowInternalClient.class);
        var users = mock(UserScopeInternalClient.class);
        var notifications = mock(MerchantNotificationClient.class);
        when(windows.getWindow(7L, "token")).thenReturn(ApiResponse.success(window()));
        when(users.managersByWindow(7L, 3L, "token"))
                .thenReturn(ApiResponse.success(List.of(11L)));

        new MerchantNotificationPublisher(windows, users, notifications, "token")
                .refundPending(order(), new BigDecimal("12.00"));

        ArgumentCaptor<MerchantNotificationClient.Request> request =
                ArgumentCaptor.forClass(MerchantNotificationClient.Request.class);
        verify(notifications).send(eq("token"), request.capture());
        assertEquals("REFUND_PENDING", request.getValue().kind());
        assertTrue(request.getValue().eventId().endsWith(":REFUND_PENDING"));
        assertEquals(new BigDecimal("12.00"), request.getValue().amount());
    }

    @Test
    void shouldWaitForCommitBeforeSending() {
        var windows = mock(WindowInternalClient.class);
        var users = mock(UserScopeInternalClient.class);
        var notifications = mock(MerchantNotificationClient.class);
        when(windows.getWindow(7L, "token")).thenReturn(ApiResponse.success(window()));
        when(users.managersByWindow(7L, 3L, "token"))
                .thenReturn(ApiResponse.success(List.of(11L)));

        TransactionSynchronizationManager.initSynchronization();
        try {
            new MerchantNotificationPublisher(windows, users, notifications, "token").newOrder(order());
            // 事务未提交前只登记回调，不能提前把“订单已支付”的待办发出去。
            verifyNoInteractions(notifications);

            for (TransactionSynchronization synchronization
                    : TransactionSynchronizationManager.getSynchronizations()) {
                synchronization.afterCommit();
            }
            verify(notifications).send(eq("token"), any(MerchantNotificationClient.Request.class));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private WindowInfoVO window() {
        WindowInfoVO window = new WindowInfoVO();
        window.setWindowId(7L);
        window.setRestaurantId(3L);
        window.setWindowName("一号档口");
        return window;
    }

    private OrderDO order() {
        OrderDO order = new OrderDO();
        order.setOrderId(9L);
        order.setOrderNo("SO-1");
        order.setWindowId(7L);
        order.setPayableAmount(new BigDecimal("28.50"));
        return order;
    }
}
