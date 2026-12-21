package com.hbue.ordering.ai.task;

import com.hbue.ordering.ai.client.AiNotificationChatClient;
import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.mapper.AiMessageOutboxMapper;
import com.hbue.ordering.ai.model.AiMessageOutboxDO;
import com.hbue.ordering.ai.service.impl.AiMessageOutboxServiceImpl;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.redis.ScheduledTaskLock;
import com.hbue.ordering.common.response.ApiResponse;
import feign.FeignException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 展示消息投递器单元测试。
 *
 * <p>补齐 P1-1 标记的缺口：投递链路此前只有成功路径的运行期证据，失败重试、确定性
 * 失败死信、租约互斥与令牌缺失跳过均无单测。本测试用 Mapper 与 Feign 客户端桩，
 * 不连接数据库、通知服务或 Redis。覆盖如下分支：</p>
 * <ol>
 *     <li>投递成功：创建会话 + 追加消息都成功时标记 delivered，不产生重试。</li>
 *     <li>瞬时失败：追加消息抛 FeignException 时按指数退避安排重投，attempts+1。</li>
 *     <li>确定性失败：业务码 COMMON_403 视为不可重试，直接置为死信（attempts 到达上限）。</li>
 *     <li>租约未获取：另一个实例持锁时整轮跳过，不扫描、不投递。</li>
 *     <li>令牌缺失：内部令牌未配置时整轮跳过，避免把消息重试到死信。</li>
 * </ol>
 *
 * <p>测试构造的 {@link AiMessageOutboxDO} 只含定位字段，不填对话正文，避免把用户内容
 * 带入测试断言；断言聚焦在重试次数、退避时间与是否标记成功。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
class AiMessageOutboxPublisherTest {

    /**
     * 投递任务数据访问桩。
     */
    private AiMessageOutboxMapper outboxMapper;

    /**
     * 通知服务聊天客户端桩。
     */
    private AiNotificationChatClient notificationChatClient;

    /**
     * 共享调度租约桩。
     */
    private ScheduledTaskLock scheduledTaskLock;

    /**
     * 业务参数配置：默认值即生产默认。
     */
    private AiProperties properties;

    /**
     * 测试用内部令牌，非空以通过配置检查。
     */
    private static final String INTERNAL_TOKEN = "test-internal-token";

    /**
     * 初始化全部桩对象。
     */
    @BeforeEach
    void setUp() {
        outboxMapper = mock(AiMessageOutboxMapper.class);
        notificationChatClient = mock(AiNotificationChatClient.class);
        scheduledTaskLock = mock(ScheduledTaskLock.class);
        properties = new AiProperties();
    }

    /**
     * 构造被测投递器。
     *
     * @return 投递器实例
     */
    private AiMessageOutboxPublisher newPublisher() {
        return new AiMessageOutboxPublisher(
                outboxMapper, notificationChatClient, properties, scheduledTaskLock, INTERNAL_TOKEN);
    }

    /**
     * 构造一条待投递任务。
     *
     * @param attempts 已尝试次数
     * @return 投递任务
     */
    private AiMessageOutboxDO row(int attempts) {
        AiMessageOutboxDO row = new AiMessageOutboxDO();
        row.setId(1L);
        row.setEventUuid("event-1");
        row.setConversationId("conv-1");
        row.setUserId(5L);
        row.setUserMessageUuid("user-msg-1");
        row.setMessageUuid("ai-msg-1");
        row.setAttempts(attempts);
        return row;
    }

    /**
     * 构造一个可关闭的租约桩。Mockito 可 mock final 内部类，close 为空实现。
     *
     * @return 租约桩
     */
    @SuppressWarnings("unchecked")
    private ScheduledTaskLock.Lease lease() {
        return mock(ScheduledTaskLock.Lease.class);
    }

    /**
     * 校验成功路径：会话创建与消息追加都成功时标记投递完成，不安排重试。
     */
    @Test
    void shouldMarkDeliveredWhenDownstreamSucceeds() {
        when(scheduledTaskLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(lease());
        when(outboxMapper.selectPending(any(LocalDateTime.class), anyInt(), anyInt()))
                .thenReturn(List.of(row(0)));
        when(notificationChatClient.openAiConversation(eq(INTERNAL_TOKEN), any()))
                .thenReturn(ApiResponse.success("conv-uuid"));
        when(notificationChatClient.appendAiTurn(eq(INTERNAL_TOKEN), any()))
                .thenReturn(ApiResponse.success(null));

        newPublisher().publishPendingTurns();

        verify(outboxMapper).markDelivered(eq(1L), any(LocalDateTime.class));
        verify(outboxMapper, never()).markFailed(anyLong(), anyInt(),
                any(LocalDateTime.class), anyString());
    }

    /**
     * 校验瞬时失败（下游 5xx）按指数退避安排重投，attempts 递增且记录 HTTP 状态摘要。
     */
    @Test
    void shouldScheduleBackoffRetryOnTransientFailure() {
        when(scheduledTaskLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(lease());
        when(outboxMapper.selectPending(any(LocalDateTime.class), anyInt(), anyInt()))
                .thenReturn(List.of(row(0)));
        when(notificationChatClient.openAiConversation(eq(INTERNAL_TOKEN), any()))
                .thenReturn(ApiResponse.success("conv-uuid"));
        // 用桩模拟下游 5xx：describeFailure 只读取 status()，mock 返回 503 即可。
        FeignException transientFailure = mock(FeignException.class);
        when(transientFailure.status()).thenReturn(503);
        when(notificationChatClient.appendAiTurn(eq(INTERNAL_TOKEN), any()))
                .thenThrow(transientFailure);

        newPublisher().publishPendingTurns();

        ArgumentCaptor<Integer> attempts = ArgumentCaptor.forClass(Integer.class);
        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(outboxMapper).markFailed(eq(1L), attempts.capture(), any(LocalDateTime.class), reason.capture());
        assertEquals(1, attempts.getValue());
        assertTrue(reason.getValue().startsWith("HTTP"));
        verify(outboxMapper, never()).markDelivered(anyLong(), any(LocalDateTime.class));
    }

    /**
     * 校验确定性失败（COMMON_403）被判为死信：attempts 直接置为上限，不再重投。
     */
    @Test
    void shouldDeadLetterOnForbidden() {
        when(scheduledTaskLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(lease());
        when(outboxMapper.selectPending(any(LocalDateTime.class), anyInt(), anyInt()))
                .thenReturn(List.of(row(0)));
        when(notificationChatClient.openAiConversation(eq(INTERNAL_TOKEN), any()))
                .thenReturn(ApiResponse.failure(CommonErrorCode.FORBIDDEN, "仅学生可使用"));

        newPublisher().publishPendingTurns();

        ArgumentCaptor<Integer> attempts = ArgumentCaptor.forClass(Integer.class);
        verify(outboxMapper).markFailed(eq(1L), attempts.capture(), any(LocalDateTime.class), anyString());
        assertEquals(properties.getMessageOutbox().getMaxAttempts(), attempts.getValue());
        verify(notificationChatClient, never()).appendAiTurn(anyString(), any());
    }

    /**
     * 校验租约未获取时整轮跳过：不扫描待投递任务，也不调用下游。
     */
    @Test
    void shouldSkipRoundWhenLeaseNotAcquired() {
        when(scheduledTaskLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(null);

        newPublisher().publishPendingTurns();

        verifyNoInteractions(outboxMapper);
        verifyNoInteractions(notificationChatClient);
    }

    /**
     * 校验内部令牌缺失时整轮跳过，避免配置错误把消息重试到死信。
     */
    @Test
    void shouldSkipRoundWhenInternalTokenMissing() {
        AiMessageOutboxPublisher publisher = new AiMessageOutboxPublisher(
                outboxMapper, notificationChatClient, properties, scheduledTaskLock, "");

        publisher.publishPendingTurns();

        verifyNoInteractions(scheduledTaskLock);
        verifyNoInteractions(outboxMapper);
        verifyNoInteractions(notificationChatClient);
    }

    /**
     * 校验入队服务在对话标识缺失时跳过，不调用 Mapper 插入。
     */
    @Test
    void shouldSkipEnqueueWhenConversationIdBlank() {
        // 入队服务与投递器分属不同类；此处仅断言空标识被忽略，不产生插入。
        AiMessageOutboxServiceImpl service = new AiMessageOutboxServiceImpl(outboxMapper);
        service.enqueueTurn(new com.hbue.ordering.ai.dto.AiMessageOutboxCommand(
                "  ", 5L, "问题", "回答", "assistant", "qwen", 1, 1));

        verifyNoInteractions(outboxMapper);
    }

    /**
     * 校验成功投递时租约被释放（try-with-resources 关闭）。
     */
    @Test
    void shouldCloseLeaseAfterRound() {
        ScheduledTaskLock.Lease mockLease = lease();
        when(scheduledTaskLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(mockLease);
        when(outboxMapper.selectPending(any(LocalDateTime.class), anyInt(), anyInt()))
                .thenReturn(List.of());

        newPublisher().publishPendingTurns();

        verify(mockLease).close();
        assertNotNull(mockLease);
    }
}
