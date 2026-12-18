package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.service.AiChatGateway;
import com.hbue.ordering.ai.service.AiCircuitBreaker;
import com.hbue.ordering.ai.service.AiInvocationLogService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.ai.support.AiTransientFailureClassifier;
import com.hbue.ordering.common.core.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;

/**
 * 对话模型调用网关实现：降级链、瞬时失败重试与熔断。
 *
 * <p><b>重试规则</b>：同一跳内只对
 * {@link AiTransientFailureClassifier 瞬时失败}重试，且尝试次数与总时长都有限；
 * 参数错误、鉴权失败等确定性失败直接进入下一跳。非瞬时失败也会累计熔断计数，因为
 * 鉴权错误等配置问题同样会让该提供方在冷却期内持续失败，继续打过去没有意义。</p>
 *
 * <p><b>审计口径</b>：每一次真实调用尝试都写一条失败审计（提供方、模型、耗时、
 * 错误码）；所有跳都在调用前被熔断跳过时，补一条降级失败审计。成功审计由对话服务
 * 在拿到回答后写入，并记录本实现返回的实际提供方与模型。</p>
 *
 * <p>本类不做输入防护、配额、会话读写，也不记录用户输入或模型回答正文。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
public class AiChatGatewayImpl implements AiChatGateway {

    /**
     * 日志对象：只记录场景、提供方、模型、尝试次数、耗时与异常类型。
     */
    private static final Logger log = LoggerFactory.getLogger(AiChatGatewayImpl.class);

    /**
     * 按顺序尝试的模型跳，第一个为主模型，之后为备用模型。
     */
    private final List<Hop> hops;

    /**
     * 按提供方计数的熔断器。
     */
    private final AiCircuitBreaker circuitBreaker;

    /**
     * 瞬时失败判定器。
     */
    private final AiTransientFailureClassifier failureClassifier;

    /**
     * 调用审计写入服务，用于逐跳记录失败。
     */
    private final AiInvocationLogService invocationLogService;

    /**
     * 运行指标：记录每跳尝试与熔断跳过。
     */
    private final AiMetrics metrics;

    /**
     * 重试与超时参数。
     */
    private final AiProperties.Resilience resilience;

    /**
     * 创建模型调用网关实现。
     *
     * @param hops                 模型跳列表，不能为空
     * @param circuitBreaker       熔断器
     * @param failureClassifier    瞬时失败判定器
     * @param invocationLogService 调用审计写入服务
     * @param metrics              运行指标
     * @param properties           AI 业务参数配置
     * @throws IllegalArgumentException 模型跳列表为空时抛出
     */
    public AiChatGatewayImpl(List<Hop> hops,
                             AiCircuitBreaker circuitBreaker,
                             AiTransientFailureClassifier failureClassifier,
                             AiInvocationLogService invocationLogService,
                             AiMetrics metrics,
                             AiProperties properties) {
        if (hops == null || hops.isEmpty()) {
            throw new IllegalArgumentException("AI 模型降级链不能为空");
        }
        this.hops = List.copyOf(hops);
        this.circuitBreaker = circuitBreaker;
        this.failureClassifier = failureClassifier;
        this.invocationLogService = invocationLogService;
        this.metrics = metrics;
        this.resilience = properties.getResilience();
    }

    /**
     * 按降级链执行一次对话模型调用。
     *
     * @param messages 已装配好的系统指令、历史与本轮输入
     * @param context  审计上下文：用户、场景与 Prompt 版本
     * @return 模型响应及实际生效的提供方与模型
     * @throws BusinessException 整条链没有可用模型或全部调用失败时抛出
     *                           {@link AiErrorCode#MODEL_DEGRADED}
     */
    @Override
    public Result call(List<Message> messages, CallContext context) {
        long startedAt = System.nanoTime();
        boolean attempted = false;
        RuntimeException lastFailure = null;
        int maxAttempts = resilience.isEnabled() ? resilience.getMaxAttemptsPerHop() : 1;

        for (Hop hop : hops) {
            if (deadlineExceeded(startedAt)) {
                break;
            }
            AiCircuitBreaker.Decision decision = circuitBreaker.allow(hop.provider());
            if (decision == AiCircuitBreaker.Decision.DENY) {
                // 熔断打开：本跳不发起调用，直接尝试下一跳。跳过本身不是调用失败，
                // 只记指标，不写调用审计。
                metrics.circuitSkipped(hop.provider());
                // 熔断期间的跳过是预期行为，按 DEBUG 记录，避免故障时每个请求都刷 WARN；
                // 打开/关闭的状态变化已由熔断器以 WARN 记录，数量趋势看指标。
                log.debug("AI 提供方熔断中，跳过该跳，scene={}，provider={}，model={}",
                        context.sceneCode(), hop.provider(), hop.model());
                continue;
            }
            boolean probe = decision == AiCircuitBreaker.Decision.PROBE;

            for (int attempt = 1; attempt <= maxAttempts; attempt++) {
                if (deadlineExceeded(startedAt)) {
                    break;
                }
                long attemptStartedAt = System.nanoTime();
                try {
                    ChatResponse response = hop.chatModel().call(new Prompt(messages));
                    circuitBreaker.recordSuccess(hop.provider());
                    metrics.modelAttempt(hop.provider(), hop.model(), true, attempt > 1);
                    return new Result(response, hop.provider(), hop.model());
                } catch (RuntimeException failure) {
                    lastFailure = failure;
                    attempted = true;
                    long durationMs = elapsedMillis(attemptStartedAt);
                    boolean retryable = failureClassifier.isTransient(failure);
                    invocationLogService.recordFailure(
                            context.userId(), context.sceneCode(), hop.provider(), hop.model(),
                            context.promptVersion(), AiErrorCode.MODEL_UNAVAILABLE.code(), durationMs);
                    metrics.modelAttempt(hop.provider(), hop.model(), false, attempt > 1);
                    circuitBreaker.recordFailure(hop.provider(), probe);
                    // 探测名额已在第一次尝试时用掉，同跳后续重试按普通调用计数。
                    probe = false;
                    log.warn("AI 模型跳调用失败，scene={}，provider={}，model={}，attempt={}，"
                                    + "retryable={}，durationMs={}，exceptionType={}",
                            context.sceneCode(), hop.provider(), hop.model(), attempt,
                            retryable, durationMs, failure.getClass().getSimpleName());
                    if (!retryable || attempt >= maxAttempts) {
                        break;
                    }
                    if (!sleepBeforeRetry(startedAt)) {
                        break;
                    }
                }
            }
        }

        long durationMs = elapsedMillis(startedAt);
        if (!attempted) {
            // 所有跳都在调用前被熔断跳过：补一条失败审计，避免审计表里完全没有这次请求。
            Hop first = hops.get(0);
            invocationLogService.recordFailure(
                    context.userId(), context.sceneCode(), first.provider(), first.model(),
                    context.promptVersion(), AiErrorCode.MODEL_DEGRADED.code(), durationMs);
        }
        log.warn("AI 模型降级链全部失败，scene={}，hops={}，durationMs={}，lastExceptionType={}",
                context.sceneCode(), hops.size(), durationMs,
                lastFailure == null ? "none(全部被熔断跳过)" : lastFailure.getClass().getSimpleName());
        throw new BusinessException(AiErrorCode.MODEL_DEGRADED);
    }

    /**
     * 判断整条链的总时长预算是否已经耗尽。
     *
     * @param startedAt 本次调用开始时的纳秒时间戳
     * @return true 表示不应再发起新的尝试
     */
    private boolean deadlineExceeded(long startedAt) {
        return elapsedMillis(startedAt) >= resilience.getTotalTimeoutMs();
    }

    /**
     * 在两次尝试之间退避；预算不足时不再等待。
     *
     * <p>退避前先检查「已耗时 + 退避时长」是否超过总预算，超过就直接结束本跳，
     * 避免等待完之后已经没有时间发起下一次调用。线程被中断时恢复中断标记并结束
     * 重试：中断通常意味着调用方已取消请求，继续重试没有意义。</p>
     *
     * @param startedAt 本次调用开始时的纳秒时间戳
     * @return true 表示可以继续下一次尝试
     */
    private boolean sleepBeforeRetry(long startedAt) {
        long backoff = resilience.getRetryBackoffMs();
        if (backoff <= 0) {
            return !deadlineExceeded(startedAt);
        }
        if (elapsedMillis(startedAt) + backoff >= resilience.getTotalTimeoutMs()) {
            return false;
        }
        try {
            Thread.sleep(backoff);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * 计算从起始纳秒到当前的毫秒耗时，最小为 0。
     *
     * @param startedAt {@link System#nanoTime()} 记录的起始时刻
     * @return 耗时毫秒数
     */
    private long elapsedMillis(long startedAt) {
        return Math.max(0L, (System.nanoTime() - startedAt) / 1_000_000L);
    }
}
