package com.hbue.ordering.ai.task;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.mapper.AiMessageOutboxMapper;
import com.hbue.ordering.common.redis.ScheduledTaskLock;
import org.junit.jupiter.api.Test;
import org.springframework.ai.session.SessionService;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 会话留存清理任务测试：验证租约互斥与清理调用。
 *
 * @author order-system
 * @date 2026-12-24
 */
class AiSessionCleanupTaskTest {

    private final SessionService sessionService = mock(SessionService.class);
    private final AiMessageOutboxMapper outboxMapper = mock(AiMessageOutboxMapper.class);
    private final ScheduledTaskLock locks = mock(ScheduledTaskLock.class);
    private final AiProperties properties = new AiProperties();
    private final AiSessionCleanupTask task =
            new AiSessionCleanupTask(sessionService, outboxMapper, properties, locks);

    /**
     * 抢到租约时删除过期会话与超期投递账本。
     */
    @Test
    void deletesExpiredSessionsAndOutboxWhenLeaseAcquired() {
        ScheduledTaskLock.Lease lease = mock(ScheduledTaskLock.Lease.class);
        when(locks.tryAcquire(eq("ai-session-cleanup"), any(Duration.class))).thenReturn(lease);
        when(sessionService.deleteExpiredSessions(any(Instant.class))).thenReturn(3);
        when(outboxMapper.deleteCreatedBefore(any())).thenReturn(5);

        task.cleanup();

        verify(sessionService).deleteExpiredSessions(any(Instant.class));
        verify(outboxMapper).deleteCreatedBefore(any());
        verify(lease).close();
    }

    /**
     * 未抢到租约时本轮跳过，不访问数据库。
     */
    @Test
    void skipsWhenLeaseUnavailable() {
        when(locks.tryAcquire(eq("ai-session-cleanup"), any(Duration.class))).thenReturn(null);

        task.cleanup();

        verify(sessionService, never()).deleteExpiredSessions(any(Instant.class));
        verify(outboxMapper, never()).deleteCreatedBefore(any());
    }

    /**
     * 清理异常不向调度线程抛出，下一轮会重新扫描。
     */
    @Test
    void swallowsRuntimeFailure() {
        ScheduledTaskLock.Lease lease = mock(ScheduledTaskLock.Lease.class);
        when(locks.tryAcquire(eq("ai-session-cleanup"), any(Duration.class))).thenReturn(lease);
        when(sessionService.deleteExpiredSessions(any(Instant.class))).thenThrow(new IllegalStateException("db down"));

        assertDoesNotThrow(task::cleanup);
        verify(lease).close();
    }
}
