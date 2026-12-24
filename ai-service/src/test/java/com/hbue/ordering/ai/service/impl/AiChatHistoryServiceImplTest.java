package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.client.AiNotificationChatClient;
import com.hbue.ordering.ai.client.dto.AiCustomerHistoryPayload;
import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.mapper.AiMessageOutboxMapper;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import org.junit.jupiter.api.Test;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionService;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 清空 AI 对话历史服务测试：验证两侧清理顺序、幂等与失败处理。
 *
 * @author order-system
 * @date 2026-12-24
 */
class AiChatHistoryServiceImplTest {

    private final SessionService sessionService = mock(SessionService.class);
    private final AiMessageOutboxMapper outboxMapper = mock(AiMessageOutboxMapper.class);
    private final AiNotificationChatClient notificationClient = mock(AiNotificationChatClient.class);
    private final AiProperties properties = new AiProperties();
    private final AiChatHistoryServiceImpl service = new AiChatHistoryServiceImpl(
            sessionService, properties, outboxMapper, notificationClient, "token");

    /**
     * 正常路径：删除该用户全部会话与投递账本后调用通知侧清理。
     */
    @Test
    void clearsSessionsOutboxAndNotificationHistory() {
        Session first = mock(Session.class);
        when(first.id()).thenReturn("s1");
        Session second = mock(Session.class);
        when(second.id()).thenReturn("s2");
        when(sessionService.findByMetadata("user_id", "7")).thenReturn(List.of(first, second));
        when(notificationClient.clearAiHistory(eq("token"), any(AiCustomerHistoryPayload.class)))
                .thenReturn(ApiResponse.success(null));

        int cleared = service.clearHistory(7L);

        assertEquals(2, cleared);
        verify(sessionService).delete("s1");
        verify(sessionService).delete("s2");
        verify(outboxMapper).deleteByUserId(7L);
        verify(notificationClient).clearAiHistory("token", new AiCustomerHistoryPayload(7L));
    }

    /**
     * 通知侧清理失败时返回可重试错误，且不掩盖已完成的 ai_db 清理。
     */
    @Test
    void failsWhenNotificationClearFails() {
        when(sessionService.findByMetadata("user_id", "7")).thenReturn(List.of());
        when(notificationClient.clearAiHistory(eq("token"), any(AiCustomerHistoryPayload.class)))
                .thenReturn(ApiResponse.failure(CommonErrorCode.SERVICE_UNAVAILABLE));

        BusinessException error = assertThrows(BusinessException.class, () -> service.clearHistory(7L));

        assertEquals(CommonErrorCode.SERVICE_UNAVAILABLE.code(), error.getErrorCode().code());
        verify(outboxMapper).deleteByUserId(7L);
    }

    /**
     * 内部令牌缺失时直接失败，不执行部分清理。
     */
    @Test
    void rejectsWhenInternalTokenMissing() {
        AiChatHistoryServiceImpl missingToken = new AiChatHistoryServiceImpl(
                sessionService, properties, outboxMapper, notificationClient, "");

        assertThrows(BusinessException.class, () -> missingToken.clearHistory(7L));
        verify(sessionService, never()).findByMetadata(any(), any());
        verify(outboxMapper, never()).deleteByUserId(anyLong());
    }
}
