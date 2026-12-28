package com.hbue.ordering.notification.service;

import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.RedisOperationsService;
import com.hbue.ordering.notification.dto.ChatSendRequest;
import com.hbue.ordering.notification.mapper.ChatConversationMapper;
import com.hbue.ordering.notification.mapper.ChatMessageMapper;
import com.hbue.ordering.notification.mapper.ChatOutboxMapper;
import com.hbue.ordering.notification.model.ChatConversationDO;
import com.hbue.ordering.notification.model.ChatMessageDO;
import com.hbue.ordering.notification.model.ChatOutboxDO;
import com.hbue.ordering.notification.service.impl.ChatServiceImpl;
import com.hbue.ordering.order.api.vo.OrderChatContextVO;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

/**
 * 聊天业务边界测试：验证幂等、越权、期限、序号与事务事件写入意图；不连接真实数据库。
 */
class ChatServiceTest {
    static final String CHAT = "11111111-1111-4111-8111-111111111111", KEY = "22222222-2222-4222-8222-222222222222";
    final ChatConversationMapper c = mock(ChatConversationMapper.class);
    final ChatMessageMapper m = mock(ChatMessageMapper.class);
    final ChatOutboxMapper o = mock(ChatOutboxMapper.class);
    final ChatAccessService a = mock(ChatAccessService.class);
    final RedisOperationsService r = mock(RedisOperationsService.class);
    final NotificationPreferenceService p = mock(NotificationPreferenceService.class);
    final ChatService service = new ChatServiceImpl(c, m, o, a, r, p);

    ChatConversationDO conversation() {
        var row = new ChatConversationDO();
        row.setId(1L);
        row.setConversationUuid(CHAT);
        row.setOrderId(8L);
        row.setLastSeq(2L);
        row.setCustomerId(7L);
        return row;
    }

    void sender() {
        when(c.lock(CHAT)).thenReturn(conversation());
        when(a.actor(7)).thenReturn(new ChatAccessService.Actor(7, KEY, "顾客", "CUSTOMER", List.of()));
        when(a.order(8)).thenReturn(new OrderChatContextVO(8L, "O8", 7L, 3L, "店铺", "已支付", null));
    }

    /**
     * 每条聊天事件只查一次会话与订单：顾客按订单顾客编号直接命中，店主按直接窗口判定。
     */
    @Test
    void readableUsersResolvesRecipientsFromSingleConversationLookup() {
        when(c.find(CHAT)).thenReturn(conversation());
        when(a.order(8)).thenReturn(new OrderChatContextVO(8L, "O8", 7L, 3L, "店铺", "已支付", null));
        when(a.actor(9)).thenReturn(new ChatAccessService.Actor(9, KEY, "店主", "STALL_MANAGER", List.of(3L)));
        when(a.actor(10)).thenReturn(new ChatAccessService.Actor(10, KEY, "店主", "STALL_MANAGER", List.of(4L)));

        assertEquals(java.util.Set.of(7L, 9L), service.readableUsers(CHAT, List.of(7L, 9L, 10L)));

        verify(c).find(CHAT);
        verify(a, times(1)).order(8);
        // 顾客本人只比对订单事实，不再为每个连接回源用户服务。
        verify(a, never()).actor(7);
    }

    /**
     * 会话或订单事实不可用时整条事件都不推送，保持与逐条校验一致的 fail-closed。
     */
    @Test
    void readableUsersReturnsEmptyWhenConversationLookupFails() {
        when(c.find(CHAT)).thenThrow(new IllegalStateException("db down"));

        assertEquals(java.util.Set.of(), service.readableUsers(CHAT, List.of(7L)));
    }

    @Test
    void retryReturnsCommittedMessageWithoutWritingOrRateLimit() {        sender();
        var old = new ChatMessageDO();
        old.setContent("你好");
        old.setSeq(1L);
        old.setMessageUuid(KEY);
        when(m.duplicate(1, 7, KEY)).thenReturn(old);
        assertEquals(KEY, service.send(7, new ChatSendRequest(CHAT, KEY, "你好")).messageUuid());
        verify(m, never()).insert(any(ChatMessageDO.class));
        verifyNoInteractions(r, o);
    }

    /**
     * 清空 AI 展示历史：锁定 AI 会话后删除消息、已读水位、待投递事件与会话行。
     */
    @Test
    void clearAiHistoryDeletesConversationAndRelatedRows() {
        var row = new ChatConversationDO();
        row.setId(11L);
        row.setConversationUuid(CHAT);
        row.setConversationType("AI");
        row.setCustomerId(7L);
        when(c.byTypeCustomer("AI", 7L)).thenReturn(row);
        when(c.lock(CHAT)).thenReturn(row);

        assertEquals(1, service.clearAiHistory(7L));

        verify(m).deleteByConversation(11L);
        verify(m).deleteReadState(11L);
        verify(o).deleteByConversationUuid(CHAT);
        verify(c).deleteById(11L);
    }

    /**
     * 没有 AI 会话时清空操作幂等返回 0。
     */
    @Test
    void clearAiHistoryIsIdempotentWithoutConversation() {
        when(c.byTypeCustomer("AI", 7L)).thenReturn(null);

        assertEquals(0, service.clearAiHistory(7L));
        verify(c, never()).deleteById(anyLong());
    }

    /**
     * 留存清理只删除超过截止时间的 AI 会话，返回清理数量。
     */
    @Test
    void purgeExpiredAiHistoryDeletesExpiredConversations() {
        var row = new ChatConversationDO();
        row.setId(12L);
        row.setConversationUuid(CHAT);
        row.setConversationType("AI");
        row.setCustomerId(8L);
        var cutoff = java.time.LocalDateTime.now().minusDays(7);
        when(c.expiredAi(cutoff, 200)).thenReturn(List.of(row));
        when(c.lock(CHAT)).thenReturn(row);

        assertEquals(1, service.purgeExpiredAiHistory(cutoff, 200));

        verify(m).deleteByConversation(12L);
        verify(m).deleteReadState(12L);
        verify(o).deleteByConversationUuid(CHAT);
        verify(c).deleteById(12L);
    }

    @Test
    void reusedKeyCannotChangeContent() {
        sender();
        var old = new ChatMessageDO();
        old.setContent("旧内容");
        when(m.duplicate(1, 7, KEY)).thenReturn(old);
        assertThrows(BusinessException.class, () -> service.send(7, new ChatSendRequest(CHAT, KEY, "新内容")));
        verifyNoInteractions(r, o);
    }

    @Test
    void unauthorizedSendDoesNotPersist() {
        sender();
        doThrow(new BusinessException(com.hbue.ordering.common.core.error.CommonErrorCode.NOT_FOUND, "会话不存在")).when(a).check(any(), any());
        assertThrows(BusinessException.class, () -> service.send(7, new ChatSendRequest(CHAT, KEY, "你好")));
        verify(m, never()).insert(any(ChatMessageDO.class));
    }

    @Test
    void expiredConversationIsReadOnly() {
        sender();
        when(a.canSend(any())).thenReturn(false);
        assertThrows(BusinessException.class, () -> service.send(7, new ChatSendRequest(CHAT, KEY, "你好")));
        verifyNoInteractions(r, o);
    }

    @Test
    void successfulSendAdvancesSequenceAndWritesOutbox() {
        sender();
        when(a.canSend(any())).thenReturn(true);
        when(r.increment(anyString(), any(java.time.Duration.class))).thenReturn(1L);
        var saved = service.send(7, new ChatSendRequest(CHAT, KEY, "你好"));
        assertEquals(3, saved.seq());
        verify(c).advance(1, 3, "你好");
        verify(o).insert(any(ChatOutboxDO.class));
    }

    @Test
    void readingBeyondHistoryIsRejected() {
        when(c.find(CHAT)).thenReturn(conversation());
        assertThrows(BusinessException.class, () -> service.read(7, CHAT, 3));
        verify(m, never()).read(anyLong(), anyLong(), anyLong());
    }

    @Test
    void initialConversationUsesCurrentReadAfterConcurrentInsert() {
        when(a.actor(7)).thenReturn(new ChatAccessService.Actor(7, KEY, "顾客", "CUSTOMER", List.of()));
        when(a.order(8)).thenReturn(new OrderChatContextVO(8L, "O8", 7L, 3L, "店铺", "已支付", null));
        when(a.canSend(any())).thenReturn(true);
        when(c.byOrderCurrent(8)).thenReturn(conversation());
        assertEquals(CHAT, service.open(7, 8).conversationUuid());
        verify(c).byOrderCurrent(8);
    }

    @Test
    void missingSavedConversationAfterInsertReturnsConflictNotNpe() {
        // 回归测试：插入被非订单唯一键静默吸收导致当前读为空时，必须返回业务冲突而不是 NullPointerException。
        when(a.actor(7)).thenReturn(new ChatAccessService.Actor(7, KEY, "顾客", "CUSTOMER", List.of()));
        when(a.order(8)).thenReturn(new OrderChatContextVO(8L, "O8", 7L, 3L, "店铺", "已支付", null));
        when(a.canSend(any())).thenReturn(true);
        when(c.byOrder(8)).thenReturn(null);
        when(c.byOrderCurrent(8)).thenReturn(null);
        var error = assertThrows(BusinessException.class, () -> service.open(7, 8));
        assertEquals("COMMON_409", error.getErrorCode().code());
        verify(o, never()).insert(any(ChatOutboxDO.class));
    }
}
