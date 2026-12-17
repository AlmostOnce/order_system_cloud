package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.service.AiInvocationLogService;
import com.hbue.ordering.ai.service.AiModelCatalog;
import com.hbue.ordering.ai.service.AiSessionCompactor;
import com.hbue.ordering.ai.service.AiTokenUsage;
import com.hbue.ordering.ai.support.UsageCapturingChatModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.compaction.ChatModelSummarizer;
import org.springframework.ai.session.compaction.CompactionResult;
import org.springframework.ai.session.compaction.CompactionStrategy;
import org.springframework.ai.session.compaction.CompactionTrigger;
import org.springframework.ai.session.compaction.CompactionWindow;
import org.springframework.ai.session.compaction.CompositeCompactionTrigger;
import org.springframework.ai.session.compaction.TokenCountTrigger;
import org.springframework.ai.session.compaction.TurnCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * 基于 Spring AI Session 栈的会话压缩实现。
 *
 * <p>触发与策略直接用官方构件：{@code TurnCountTrigger}（轮数超上限）与
 * {@code TokenCountTrigger}（token 估算超阈值）取先到者作为触发条件，
 * {@code WindowCompactionStrategy} 负责「窗口内保留原文、窗口外折成摘要」，摘要由
 * {@code ChatModelSummarizer} 用当前对话模型生成。压缩产物是会话内的合成事件，
 * 不额外建摘要表，也没有「摘要与原文水位不一致」的问题。</p>
 *
 * <p><strong>失败识别</strong>：官方摘要器会吞掉模型调用异常并返回空摘要，此时
 * 视图保持不变、{@code compact} 返回「未变化」。只看返回值无法区分「没到触发条件」
 * 和「摘要生成失败」，因此在摘要器上挂失败回调来识别真实失败——否则每次对话都会
 * 白调一次注定失败的模型。</p>
 *
 * <p><strong>并发与顺序</strong>：压缩任务提交到专用单线程执行器，与用户请求分离，
 * 不会把摘要耗时叠加到响应上；同一时刻只有一个压缩在跑，也不会与本地模型争抢资源。
 * 压缩本身的写入由框架的版本校验保证并发安全。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Component
public class AiSessionCompactorImpl implements AiSessionCompactor {

    /**
     * 日志对象。只记录会话标识、计数与异常类型，不记录对话正文。
     */
    private static final Logger log = LoggerFactory.getLogger(AiSessionCompactorImpl.class);

    /**
     * 压缩调用在调用审计里的场景码。
     *
     * <p>这是内部维护场景，不是业务场景：它不在 {@code ai_scene_config} 里登记，
     * 也没有对应的版本化 Prompt，只用于把摘要生成的 token 与耗时单独归因。</p>
     */
    private static final String SCENE_COMPACTION = "assistant_compact";

    /**
     * 被跟踪的失败会话数量上限。超过后清理已过期的条目，避免长期运行内存增长。
     */
    private static final int MAX_TRACKED_SESSIONS = 2048;

    /**
     * 会话服务，用于执行压缩。
     */
    private final SessionService sessionService;

    /**
     * 业务参数配置，提供压缩开关、阈值与退避参数。
     */
    private final AiProperties properties;

    /**
     * 调用审计写入服务，用于记录压缩调用的成本。
     */
    private final AiInvocationLogService invocationLogService;

    /**
     * 模型目录，提供提供方与模型名用于审计。
     */
    private final AiModelCatalog modelCatalog;

    /**
     * 压缩任务执行器，单线程串行。
     */
    private final Executor executor;

    /**
     * 压缩触发条件：轮数或 token 任一超限即触发。
     */
    private final CompactionTrigger trigger;

    /**
     * 压缩策略；没有可用对话模型时为 null，表示压缩不可用。
     */
    private final CompactionStrategy strategy;

    /**
     * 捕获摘要调用用量的模型装饰器；没有可用对话模型时为 null。
     */
    private final UsageCapturingChatModel usageCapturingModel;

    /**
     * 摘要生成是否失败。官方摘要器吞掉异常，只能靠失败回调感知。
     */
    private final ThreadLocal<Boolean> summarizationFailed = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /**
     * 各会话的压缩失败状态。只有失败过的会话才会在此留痕，成功后立即移除。
     */
    private final Map<String, SessionState> states = new ConcurrentHashMap<>();

    /**
     * 创建压缩实现。
     *
     * @param sessionService         会话服务
     * @param properties             业务参数配置
     * @param invocationLogService   调用审计写入服务
     * @param modelCatalog           模型目录
     * @param chatModelProvider      对话模型延迟获取器
     * @param executor               压缩任务执行器
     */
    public AiSessionCompactorImpl(SessionService sessionService,
                                  AiProperties properties,
                                  AiInvocationLogService invocationLogService,
                                  AiModelCatalog modelCatalog,
                                  ObjectProvider<ChatModel> chatModelProvider,
                                  @Qualifier("aiCompactionExecutor") Executor executor) {
        this.sessionService = sessionService;
        this.properties = properties;
        this.invocationLogService = invocationLogService;
        this.modelCatalog = modelCatalog;
        this.executor = executor;

        // 轮数与 token 两个维度取先到者：对话轮数多但每轮很短，或轮数少但内容很长，
        // 两种情况都应该被压缩覆盖。
        this.trigger = CompositeCompactionTrigger.anyOf(
                new TurnCountTrigger(properties.getMemory().getContextTurns()),
                TokenCountTrigger.builder().threshold(properties.getMemory().getContextMaxTokens()).build());

        ChatModel chatModel = chatModelProvider.getIfUnique();
        if (chatModel == null) {
            // 没有唯一可用的对话模型时不装配压缩：会话照常累积，装载历史时仍按轮数与
            // token 预算裁剪，模型看到的上下文仍然有界。
            this.usageCapturingModel = null;
            this.strategy = null;
            log.warn("未找到唯一可用的 ChatModel，会话压缩不可用；历史仍按轮数与 token 预算裁剪");
        } else {
            this.usageCapturingModel = new UsageCapturingChatModel(chatModel);
            this.strategy = WindowCompactionStrategy.builder()
                    // 窗口保留的轮数与「压缩后保留原文的轮数」是同一个口径：
                    // 窗口内保持原文，窗口外被折成摘要。
                    .window(CompactionWindow.lastTurns(properties.getMemory().getSummaryKeepTurns()))
                    .summarizer(ChatModelSummarizer.builder(usageCapturingModel)
                            // 官方摘要器会吞掉模型调用异常并返回空摘要，必须用这个钩子
                            // 感知真实失败，否则无法区分「没到触发条件」与「摘要失败」。
                            .onSummarizationFailure(request -> summarizationFailed.set(Boolean.TRUE))
                            .build())
                    .build();
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void compactAsync(String sessionId, long userId) {
        if (!properties.getMemory().getCompaction().isEnabled()
                || sessionId == null || sessionId.isBlank() || strategy == null) {
            return;
        }
        SessionState state = resolveState(sessionId);
        if (state != null && (state.historyWriteBlocked || state.nextEligibleAtMillis > System.currentTimeMillis())) {
            // 冷却期内不重试，避免下游故障时每轮对话都白调一次模型。
            return;
        }
        evictExpiredStates();
        try {
            executor.execute(() -> runCompaction(sessionId, userId));
        } catch (RejectedExecutionException busy) {
            // 队列满：压缩是尽力而为的维护动作，丢弃本轮不影响对话，下一轮会再次触发。
            log.warn("会话压缩任务队列已满，本轮跳过，sessionId={}", sessionId);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean allowHistoryWrite(String sessionId) {
        SessionState state = resolveState(sessionId);
        return state == null || !state.historyWriteBlocked;
    }

    /**
     * 执行一次压缩。
     *
     * @param sessionId 会话标识
     * @param userId    会话归属用户内部编号
     */
    private void runCompaction(String sessionId, long userId) {
        long startedAt = System.nanoTime();
        summarizationFailed.set(Boolean.FALSE);
        usageCapturingModel.clearUsage();
        CompactionResult result;
        try {
            result = sessionService.compact(sessionId, trigger, strategy);
        } catch (RuntimeException failure) {
            onFailure(sessionId, failure);
            return;
        }
        long durationMs = elapsedMillis(startedAt);
        if (Boolean.TRUE.equals(summarizationFailed.get())) {
            // 摘要生成失败：框架吞掉了异常并保持视图不变，这里按失败处理。
            onFailure(sessionId, new IllegalStateException("摘要生成失败"));
            return;
        }
        if (result.isUnchanged()) {
            // 未到触发条件或没有可压缩内容：不是失败，清掉失败计数。
            states.remove(sessionId);
            return;
        }
        states.remove(sessionId);
        AiTokenUsage usage = usageCapturingModel.lastUsage();
        // 压缩是内部维护调用：不计入用户配额，但按独立场景码记审计，使成本可归因。
        invocationLogService.recordSuccess(userId, SCENE_COMPACTION, modelCatalog.provider(),
                modelCatalog.model(), null, usage, durationMs);
        log.info("会话压缩完成，sessionId={}，coveredEvents={}，tokensSaved={}，totalTokens={}，durationMs={}",
                sessionId, result.coveredEventCount(), result.tokensEstimatedSaved(),
                usage.totalTokens(), durationMs);
    }

    /**
     * 处理一次压缩失败。
     *
     * <p>失败先退避重试；连续失败达到上限后暂停写入历史，避免事件表在下游故障期间
     * 无限膨胀。暂停是有限度的：冷却结束后自动解除，下一次压缩成功后完全恢复。</p>
     *
     * @param sessionId 会话标识
     * @param failure   失败异常
     */
    private void onFailure(String sessionId, RuntimeException failure) {
        AiProperties.Memory.Compaction compaction = properties.getMemory().getCompaction();
        SessionState state = states.computeIfAbsent(sessionId, key -> new SessionState());
        state.consecutiveFailures++;
        state.nextEligibleAtMillis = System.currentTimeMillis() + compaction.getRetryDelayMs();
        if (state.consecutiveFailures >= compaction.getMaxConsecutiveFailures()) {
            state.historyWriteBlocked = true;
            state.blockedUntilMillis = System.currentTimeMillis() + compaction.getRecoveryCooldownMs();
            log.error("会话压缩连续失败达上限，暂停写入历史，冷却结束后自动恢复，sessionId={}，failures={}",
                    sessionId, state.consecutiveFailures);
        } else {
            log.warn("会话压缩失败，稍后重试，sessionId={}，failures={}，exceptionType={}",
                    sessionId, state.consecutiveFailures, failure.getClass().getSimpleName());
        }
    }

    /**
     * 解析会话当前的压缩状态，必要时清理已过期的封禁。
     *
     * @param sessionId 会话标识
     * @return 状态；没有状态或冷却已结束返回 null
     */
    private SessionState resolveState(String sessionId) {
        SessionState state = states.get(sessionId);
        if (state == null) {
            return null;
        }
        if (state.historyWriteBlocked && state.blockedUntilMillis <= System.currentTimeMillis()) {
            // 冷却结束：解除封禁并清零失败计数，等待下一次压缩重新评估。
            states.remove(sessionId);
            return null;
        }
        return state;
    }

    /**
     * 清理已过期的失败状态，避免长期运行后状态表无限增长。
     */
    private void evictExpiredStates() {
        if (states.size() <= MAX_TRACKED_SESSIONS) {
            return;
        }
        long now = System.currentTimeMillis();
        states.entrySet().removeIf(entry -> entry.getValue().blockedUntilMillis <= now);
    }

    /**
     * 计算耗时（毫秒）。
     *
     * @param startedAt 起始纳秒时间
     * @return 耗时毫秒
     */
    private long elapsedMillis(long startedAt) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
    }

    /**
     * 单个会话的压缩失败状态。
     */
    private static final class SessionState {

        /**
         * 连续失败次数。
         */
        private int consecutiveFailures;

        /**
         * 是否已暂停写入历史。
         */
        private boolean historyWriteBlocked;

        /**
         * 暂停写入的到期时间。
         */
        private long blockedUntilMillis;

        /**
         * 下次允许重试的时间。
         */
        private long nextEligibleAtMillis;
    }
}
