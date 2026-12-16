package com.hbue.ordering.notification.service;

import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.notification.dto.MerchantNotificationRequest;
import com.hbue.ordering.notification.dto.NotificationDraft;
import com.hbue.ordering.notification.model.NotificationCategory;
import com.hbue.ordering.notification.service.impl.MerchantNotificationService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 商家待办通知的落库约定。
 *
 * <p>关键是类型与分类独立：商家通知不能写成学生侧 ORDER_STATUS，
 * 否则偏好开关与未读统计会串到学生身上。</p>
 */
class MerchantNotificationServiceTest {

    @Test
    void shouldWriteNewOrderAsMerchantCategory() {
        var writer = mock(SystemNotificationWriter.class);
        var service = new MerchantNotificationService(writer);

        service.send(new MerchantNotificationRequest(
                11L, "order:SO-1:NEW_ORDER", "NEW_ORDER", "SO-1",
                new BigDecimal("28.50"), "一号档口"));

        ArgumentCaptor<NotificationDraft> draft = ArgumentCaptor.forClass(NotificationDraft.class);
        verify(writer).write(draft.capture());
        assertEquals(11L, draft.getValue().recipientId());
        assertEquals("order:SO-1:NEW_ORDER", draft.getValue().eventId());
        assertEquals(MerchantNotificationService.NEW_ORDER_TYPE, draft.getValue().type());
        assertEquals(NotificationCategory.MERCHANT, draft.getValue().category());
        assertEquals("SO-1", draft.getValue().bizId());
        assertTrue(draft.getValue().content().contains("SO-1"));
        assertTrue(draft.getValue().content().contains("28.50"));
    }

    @Test
    void shouldWriteRefundPendingWithSeparateType() {
        var writer = mock(SystemNotificationWriter.class);
        var service = new MerchantNotificationService(writer);

        service.send(new MerchantNotificationRequest(
                11L, "order:SO-1:REFUND_PENDING", "REFUND_PENDING", "SO-1", null, null));

        ArgumentCaptor<NotificationDraft> draft = ArgumentCaptor.forClass(NotificationDraft.class);
        verify(writer).write(draft.capture());
        assertEquals(MerchantNotificationService.REFUND_PENDING_TYPE, draft.getValue().type());
        assertEquals(NotificationCategory.MERCHANT, draft.getValue().category());
        assertTrue(draft.getValue().content().contains("退款申请"));
    }

    @Test
    void shouldRejectInvalidRequestWithoutWriting() {
        var writer = mock(SystemNotificationWriter.class);
        var service = new MerchantNotificationService(writer);

        assertThrows(BusinessException.class, () -> service.send(new MerchantNotificationRequest(
                11L, "event", "UNKNOWN", "SO-1", null, null)));
        assertThrows(BusinessException.class, () -> service.send(new MerchantNotificationRequest(
                11L, "event", "NEW_ORDER", "", null, null)));
        verifyNoInteractions(writer);
    }
}
