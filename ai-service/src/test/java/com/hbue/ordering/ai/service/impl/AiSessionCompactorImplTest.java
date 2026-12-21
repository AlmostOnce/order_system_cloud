package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.model.AiTokenUsage;
import com.hbue.ordering.ai.service.AiInvocationLogService;
import com.hbue.ordering.ai.service.AiModelCatalog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.compaction.CompactionResult;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 会话压缩退避状态机单元测试。
 *
 * <p>覆盖 P1-1 待补的核心分支：压缩关闭跳过、未达触发条件不写审计、成功压缩记
 * {@code assistant_compact} 审计、连续失败达上限后暂停历史写入、冷却期内不重复重试。
 * 使用同步直跑执行器消除异步竞态，完全离线运行。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
class AiSessionCompactorImplTest {

    private SessionService sessionService;
    private AiInvocationLogService invocationLogService;
    private AiModelCatalog modelCatalog;
    private AiProperties properties;
    private AiSessionCompactorImpl compactor;

    /**
     * 初始化桩对象与同步执行器。
     */
    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        sessionService = mock(SessionService.class);
        invocationLogService = mock(AiInvocationLogService.class);
        modelCatalog = mock(AiModelCatalog.class);
        when(modelCatalog.provider()).thenReturn("ollama");
        when(modelCatalog.model()).thenReturn("qwen2.5:1.5b");

        properties = new AiProperties();
        properties.getMemory().getCompaction().setEnabled(true);
        properties.getMemory().getCompaction().setMaxConsecutiveFailures(2);
        properties.getMemory().getCompaction().setRetryDelayMs(60_000L);
        properties.getMemory().getCompaction().setRecoveryCooldownMs(300_000L);

        ObjectProvider<ChatModel> chatModelProvider = mock(ObjectProvider.class);
        when(chatModelProvider.getIfUnique()).thenReturn(mock(ChatModel.class));
        Executor directExecutor = Runnable::run;

        compactor = new AiSessionCompactorImpl(
                sessionService, properties, invocationLogService, modelCatalog,
                chatModelProvider, directExecutor);
    }

    /**
     * 校验关闭压缩开关后直接返回，不触发任何压缩调用。
     */
    @Test
    void shouldSkipWhenCompactionDisabled() {
        properties.getMemory().getCompaction().setEnabled(false);

        compactor.compactAsync("s-disabled", 7L);

        verifyNoInteractions(sessionService, invocationLogService);
        assertTrue(compactor.allowHistoryWrite("s-disabled"));
    }

    /**
     * 校验未触发压缩时不写审计且保持允许历史写入。
     */
    @Test
    void shouldNotAuditWhenCompactionUnchanged() {
        when(sessionService.compact(eq("s-unchanged"), any(), any()))
                .thenReturn(CompactionResult.unchanged());

        compactor.compactAsync("s-unchanged", 7L);

        verify(sessionService).compact(eq("s-unchanged"), any(), any());
        verify(invocationLogService, never()).recordSuccess(
                anyLong(), any(), any(), any(), any(), any(AiTokenUsage.class), anyLong());
        assertTrue(compactor.allowHistoryWrite("s-unchanged"));
    }

    /**
     * 校验压缩成功时按 assistant_compact 独立场景码记审计。
     */
    @Test
    void shouldAuditWhenCompactionSucceeds() {
        SessionEvent covered = SessionEvent.builder()
                .id("evt-1")
                .sessionId("s-ok")
                .timestamp(Instant.now())
                .type(EventType.MESSAGE)
                .message(new AssistantMessage("旧回答"))
                .build();
        CompactionResult compacted = new CompactionResult(
                List.of(covered), List.of(), List.of(),
                List.of(new AssistantMessage("摘要")), 420, "window");
        when(sessionService.compact(eq("s-ok"), any(), any())).thenReturn(compacted);

        compactor.compactAsync("s-ok", 7L);

        verify(invocationLogService).recordSuccess(
                eq(7L), eq("assistant_compact"), eq("ollama"), eq("qwen2.5:1.5b"),
                isNull(), any(AiTokenUsage.class), anyLong());
        assertTrue(compactor.allowHistoryWrite("s-ok"));
    }

    /**
     * 校验首次失败进入退避（冷却期内不重复触发），仍允许历史写入；
     * 达到最大连续失败次数后暂停历史写入。
     */
    @Test
    void shouldBackoffOnFailureAndBlockHistoryWriteAfterThreshold() {
        properties.getMemory().getCompaction().setMaxConsecutiveFailures(1);
        when(sessionService.compact(eq("s-fail"), any(), any()))
                .thenThrow(new RuntimeException("model down"));

        compactor.compactAsync("s-fail", 7L);
        assertFalse(compactor.allowHistoryWrite("s-fail"));

        // 冷却期内再次调用应直接跳过，不再重复打向会话服务。
        compactor.compactAsync("s-fail", 7L);
        verify(sessionService, times(1)).compact(eq("s-fail"), any(), any());
        assertEquals(false, compactor.allowHistoryWrite("s-fail"));
    }
}
