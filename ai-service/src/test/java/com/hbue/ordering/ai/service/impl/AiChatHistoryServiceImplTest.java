package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.client.AiNotificationChatClient;
import com.hbue.ordering.ai.client.dto.AiCustomerHistoryPayload;
import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.dto.AiChatHistoryResponse;
import com.hbue.ordering.ai.mapper.AiMessageOutboxMapper;
import com.hbue.ordering.ai.model.AiMessageOutboxDO;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import org.junit.jupiter.api.Test;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionService;
import java.lang.reflect.Constructor;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 清空 AI 对话历史服务测试：验证两侧对话清理、失败处理与「不触碰 L3 长期记忆」的边界。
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
     * 历史读取：按「用户 + 场景」取最近会话标识与最近若干轮，翻转为时间升序并拆成问答两条。
     */
    @Test
    void historyReturnsSceneConversationInChronologicalOrder() {
        when(outboxMapper.selectLatestConversationId(7L, "assistant")).thenReturn("c-1");
        LocalDateTime earlier = LocalDateTime.of(2026, 12, 25, 10, 0);
        LocalDateTime later = LocalDateTime.of(2026, 12, 25, 10, 5);
        when(outboxMapper.selectRecentByConversation(7L, "assistant", "c-1", 50))
                .thenReturn(List.of(row("q2", "a2", later), row("q1", "a1", earlier)));

        AiChatHistoryResponse response = service.history(7L, "");

        assertEquals("c-1", response.conversationId());
        assertEquals(4, response.messages().size());
        assertEquals("q1", response.messages().get(0).content());
        assertEquals("USER", response.messages().get(0).role());
        assertEquals("a1", response.messages().get(1).content());
        assertEquals("AI", response.messages().get(1).role());
        assertEquals("q2", response.messages().get(2).content());
        assertEquals("a2", response.messages().get(3).content());
    }

    /**
     * 无历史时返回空会话标识与空列表，前端不重置已有本地状态即可按新会话提问。
     */
    @Test
    void historyReturnsEmptyWhenNoConversation() {
        when(outboxMapper.selectLatestConversationId(7L, "poetry")).thenReturn(null);

        AiChatHistoryResponse response = service.history(7L, "poetry");

        assertEquals("", response.conversationId());
        assertEquals(0, response.messages().size());
    }

    /**
     * 内部场景不能通过学生历史接口读取，避免越权拿到非学生场景对话。
     */
    @Test
    void historyRejectsInternalScene() {
        assertThrows(BusinessException.class, () -> service.history(7L, "search_intent"));
        verify(outboxMapper, never()).selectLatestConversationId(anyLong(), any());
    }

    /**
     * 构造一条展示投递记录，仅填充历史读取关心的字段。
     */
    private static AiMessageOutboxDO row(String question, String answer, LocalDateTime createdAt) {
        AiMessageOutboxDO row = new AiMessageOutboxDO();
        row.setUserMessageUuid("u-" + question);
        row.setMessageUuid("m-" + question);
        row.setUserMessage(question);
        row.setAssistantMessage(answer);
        row.setCreatedAt(createdAt);
        return row;
    }

    /**
     * 正常路径：删除该用户全部模型会话与投递账本后调用通知侧清理，返回删除会话数。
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
     * 依赖结构校验：清空历史服务的构造器参数中不包含 AiUserMemoryService，
     * 防止后续维护者重新把「清空对话」绑定成「删除长期忌口偏好」。
     */
    @Test
    void doesNotDependOnLongTermMemoryService() {
        for (Constructor<?> ctor : AiChatHistoryServiceImpl.class.getConstructors()) {
            for (Class<?> paramType : ctor.getParameterTypes()) {
                assertFalse(paramType.getName().endsWith("AiUserMemoryService"),
                        "清空历史服务不应再依赖 AiUserMemoryService");
            }
        }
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
