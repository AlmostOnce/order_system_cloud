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
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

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
 * <p><b>工具调用</b>：请求携带工具回调时，单跳调用改走 Spring AI 的 {@code ChatClient}
 * 并由 {@code ToolCallingAdvisor} 执行「模型请求工具 → 执行工具 → 回传结果 → 再调模型」
 * 的循环；轮次上限由 {@link ToolCallingManager} 统一配置，防止模型反复调用工具放大成本。
 * 工具执行由调用方装配的只读工具对象完成，网关不决定工具权限。未携带工具时仍走
 * 原生的 {@code ChatModel.call}，保持既有行为不变。</p>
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
     * 场景级思考跳：仅当请求开启思考且已装配思考模型时放在降级链首位。
     *
     * <p>与备用模型一样不作为 Spring Bean 暴露；为 null 时表示未配置思考模型，
     * 即使场景打开 thinking_enabled 也沿用主/备链，不产生云端推理费用。</p>
     */
    private final Hop thinkingHop;

    /**
     * 预组装的「思考跳 + 主/备链」，仅在开启思考的请求上复用，避免每次请求重新建表。
     */
    private final List<Hop> thinkingHops;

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
     * 工具调用管理器：限制单工具与总调用次数，并负责执行模型请求的工具。
     */
    private final ToolCallingManager toolCallingManager;

    /**
     * 按模型缓存带工具调用能力的 ChatClient。
     *
     * <p>ChatClient 只是模型与工具助手的包装，构建一次后线程安全可复用；按 ChatModel
     * 区分主备两跳，避免每次请求重复构建顾问链。</p>
     */
    private final Map<ChatModel, ChatClient> toolChatClients = new ConcurrentHashMap<>();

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
        this(hops, null, circuitBreaker, failureClassifier, invocationLogService, metrics, properties);
    }

    /**
     * 创建带可选场景级思考跳的模型调用网关。
     *
     * @param hops                 主/备模型跳列表，不能为空
     * @param thinkingHop          可选思考模型跳；未启用思考模型时传 null
     * @param circuitBreaker       熔断器
     * @param failureClassifier    瞬时失败判定器
     * @param invocationLogService 调用审计写入服务
     * @param metrics              运行指标
     * @param properties           AI 业务参数配置
     * @throws IllegalArgumentException 模型跳列表为空时抛出
     */
    public AiChatGatewayImpl(List<Hop> hops, Hop thinkingHop,
                             AiCircuitBreaker circuitBreaker,
                             AiTransientFailureClassifier failureClassifier,
                             AiInvocationLogService invocationLogService,
                             AiMetrics metrics,
                             AiProperties properties) {
        if (hops == null || hops.isEmpty()) {
            throw new IllegalArgumentException("AI 模型降级链不能为空");
        }
        this.hops = List.copyOf(hops);
        this.thinkingHop = thinkingHop;
        if (thinkingHop == null) {
            this.thinkingHops = this.hops;
        } else {
            List<Hop> combined = new ArrayList<>(this.hops.size() + 1);
            combined.add(thinkingHop);
            combined.addAll(this.hops);
            this.thinkingHops = List.copyOf(combined);
        }
        this.circuitBreaker = circuitBreaker;
        this.failureClassifier = failureClassifier;
        this.invocationLogService = invocationLogService;
        this.metrics = metrics;
        this.resilience = properties.getResilience();
        AiProperties.Tools toolProperties = properties.getTools();
        // 工具调用上限来自配置并在启动时校验；这里再做一次兜底，避免测试或手动构造时为空。
        int maxCallsPerTool = toolProperties == null ? 2 : toolProperties.getMaxCallsPerTool();
        int maxTotalCalls = toolProperties == null ? 5 : toolProperties.getMaxTotalCalls();
        this.toolCallingManager = ToolCallingManager.builder()
                .maxCallsPerTool(maxCallsPerTool)
                .maxTotalToolCalls(maxTotalCalls)
                .build();
    }

    /**
     * 按降级链执行一次对话模型调用（不带工具）。
     *
     * @param messages 已装配好的系统指令、历史与本轮输入
     * @param context  审计上下文
     * @return 模型响应及实际生效的提供方与模型
     */
    @Override
    public Result call(List<Message> messages, CallContext context) {
        return call(messages, context, List.of());
    }

    /**
     * 按降级链执行一次对话模型调用，可携带只读工具。
     *
     * @param messages      已装配好的系统指令、历史与本轮输入
     * @param context       审计上下文：用户、场景与 Prompt 版本
     * @param toolCallbacks 本轮允许模型调用的工具回调，可为空
     * @return 模型响应及实际生效的提供方与模型
     * @throws BusinessException 整条链没有可用模型或全部调用失败时抛出
     *                           {@link AiErrorCode#MODEL_DEGRADED}
     */
    @Override
    public Result call(List<Message> messages, CallContext context, List<ToolCallback> toolCallbacks) {
        return execute(messages, context, toolCallbacks, null);
    }

    /**
     * 通过模型流逐段发送正文。已输出正文后发生错误时停止降级，避免拼接不同模型的回答。
     */
    @Override
    public Result stream(List<Message> messages, CallContext context, List<ToolCallback> tools,
                         java.util.function.Consumer<String> onText) {
        return execute(messages, context, tools, java.util.Objects.requireNonNull(onText));
    }

    /**
     * 统一执行普通和流式调用。首段正文发出前允许按既有规则重试与切换。
     * 发送失败或已输出后模型失败时立即退出，由上层释放未结算的预留。
     */
    private Result execute(List<Message> messages, CallContext context, List<ToolCallback> toolCallbacks,
                           java.util.function.Consumer<String> onText) {
        var emitted = new java.util.concurrent.atomic.AtomicBoolean();
        List<ToolCallback> tools = toolCallbacks == null ? List.of() : toolCallbacks;
        long startedAt = System.nanoTime();
        long budgetMs = resolveBudgetMs(context);
        boolean attempted = false;
        RuntimeException lastFailure = null;
        int maxAttempts = resilience.isEnabled() ? resilience.getMaxAttemptsPerHop() : 1;
        // 仅开启思考且装配了思考跳的场景才把推理模型放在首位；其余场景完全不触碰该端点，
        // 不产生思考延迟与成本。思考跳失败后仍按既有降级链回落主/备模型，不阻断对话。
        List<Hop> chain = context != null && context.thinkingEnabled() && thinkingHop != null
                ? thinkingHops : hops;

        for (Hop hop : chain) {
            if (deadlineExceeded(startedAt, budgetMs)) {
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
                if (deadlineExceeded(startedAt, budgetMs)) {
                    break;
                }
                long attemptStartedAt = System.nanoTime();
                try {
                    ChatResponse response = onText != null
                            ? streamModel(hop.chatModel(), messages, tools, text -> {
                                emitted.set(true);
                                onText.accept(text);
                            }, budgetMs)
                            : tools.isEmpty() ? hop.chatModel().call(new Prompt(messages))
                            : callWithTools(hop.chatModel(), messages, tools);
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
                    // 已发送部分正文时不能重试，否则客户端会收到重复或混合内容。
                    if (emitted.get()) throw new BusinessException(AiErrorCode.MODEL_UNAVAILABLE);
                    if (!retryable || attempt >= maxAttempts) {
                        break;
                    }
                    if (!sleepBeforeRetry(startedAt, budgetMs)) {
                        break;
                    }
                }
            }
        }

        long durationMs = elapsedMillis(startedAt);
        if (!attempted) {
            // 所有跳都在调用前被熔断跳过：补一条失败审计，避免审计表里完全没有这次请求。
            Hop first = chain.get(0);
            invocationLogService.recordFailure(
                    context.userId(), context.sceneCode(), first.provider(), first.model(),
                    context.promptVersion(), AiErrorCode.MODEL_DEGRADED.code(), durationMs);
        }
        log.warn("AI 模型降级链全部失败，scene={}，hops={}，durationMs={}，lastExceptionType={}",
                context.sceneCode(), chain.size(), durationMs,
                lastFailure == null ? "none(全部被熔断跳过)" : lastFailure.getClass().getSimpleName());
        throw new BusinessException(AiErrorCode.MODEL_DEGRADED);
    }

    /**
     * 聚合 Spring AI 的增量响应，保留最终用量供现有结算流程使用。
     * 工具场景复用现有顾问链，只有正文增量会交付客户端。
     */
    private ChatResponse streamModel(ChatModel model, List<Message> messages, List<ToolCallback> tools,
                                     java.util.function.Consumer<String> onText, long budgetMs) {
        reactor.core.publisher.Flux<ChatResponse> chunks;
        if (tools.isEmpty()) {
            chunks = model.stream(new Prompt(messages));
        } else {
            ChatClient client = toolChatClients.computeIfAbsent(model, m -> ChatClient.builder(m)
                    .defaultAdvisors(ToolCallingAdvisor.builder().toolCallingManager(toolCallingManager).build())
                    .build());
            chunks = client.prompt(new Prompt(messages)).toolCallbacks(tools).stream().chatResponse();
        }
        var result = new java.util.concurrent.atomic.AtomicReference<ChatResponse>();
        new org.springframework.ai.chat.model.MessageAggregator().aggregate(chunks.doOnNext(chunk -> {
            if (chunk.getResult() == null || chunk.getResult().getOutput() == null) return;
            String text = chunk.getResult().getOutput().getText();
            if (text != null && !text.isEmpty()) onText.accept(text);
        }), result::set).blockLast(java.time.Duration.ofMillis(budgetMs));
        return result.get();
    }

    /**
     * 带工具回调调用单个模型跳。
     *
     * <p>{@code ChatClient} 会把工具回调合并进该模型的默认选项，并在返回工具调用请求时
     * 由 {@code ToolCallingAdvisor} 执行工具、把结果追加到会话后再调用模型，直到模型给出
     * 最终回答或触发调用次数上限。工具异常在工具集内部已转换为错误结果返回模型，
     * 不会以异常形式穿透到网关。</p>
     *
     * @param chatModel     当前跳的对话模型
     * @param messages      已装配好的消息
     * @param toolCallbacks 本轮工具回调
     * @return 聚合后的最终模型响应
     */
    private ChatResponse callWithTools(ChatModel chatModel, List<Message> messages, List<ToolCallback> toolCallbacks) {
        ChatClient client = toolChatClients.computeIfAbsent(chatModel, model -> ChatClient.builder(model)
                .defaultAdvisors(ToolCallingAdvisor.builder()
                        .toolCallingManager(toolCallingManager)
                        .build())
                .build());
        return client.prompt(new Prompt(messages))
                .toolCallbacks(toolCallbacks)
                .call()
                .chatResponse();
    }

    /**
     * 解析本次调用的总时长预算：场景配置覆盖值优先，否则沿用全局配置。
     *
     * @param context 调用上下文
     * @return 正的总时长预算（毫秒）
     */
    private long resolveBudgetMs(CallContext context) {
        Integer override = context == null ? null : context.timeoutMs();
        return override != null && override > 0 ? override : resilience.getTotalTimeoutMs();
    }

    /**
     * 判断整条链的总时长预算是否已经耗尽。
     *
     * @param startedAt 本次调用开始时的纳秒时间戳
     * @param budgetMs  本次调用的总时长预算（毫秒）
     * @return true 表示不应再发起新的尝试
     */
    private boolean deadlineExceeded(long startedAt, long budgetMs) {
        return elapsedMillis(startedAt) >= budgetMs;
    }

    /**
     * 在两次尝试之间退避；预算不足时不再等待。
     *
     * <p>退避前先检查「已耗时 + 退避时长」是否超过总预算，超过就直接结束本跳，
     * 避免等待完之后已经没有时间发起下一次调用。线程被中断时恢复中断标记并结束
     * 重试：中断通常意味着调用方已取消请求，继续重试没有意义。</p>
     *
     * @param startedAt 本次调用开始时的纳秒时间戳
     * @param budgetMs  本次调用的总时长预算（毫秒）
     * @return true 表示可以继续下一次尝试
     */
    private boolean sleepBeforeRetry(long startedAt, long budgetMs) {
        long backoff = resilience.getRetryBackoffMs();
        if (backoff <= 0) {
            return !deadlineExceeded(startedAt, budgetMs);
        }
        if (elapsedMillis(startedAt) + backoff >= budgetMs) {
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
