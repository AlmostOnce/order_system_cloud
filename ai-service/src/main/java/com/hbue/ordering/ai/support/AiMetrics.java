package com.hbue.ordering.ai.support;

import com.hbue.ordering.ai.model.AiTokenUsage;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

/**
 * AI 服务运行指标。
 *
 * <p>调用事实虽然已经写入 {@code ai_invocation_log}，但表只能回答「刚才发生过什么」，
 * 回答不了「成功率多少、P95 多慢、今天烧了多少 token、向量多久没同步」。本类把
 * 这些趋势数据登记为 Micrometer 指标，经 {@code /actuator/metrics} 暴露，供告警与
 * 排查使用。</p>
 *
 * <p><b>维度基数控制</b>：标签只使用场景、提供方、模型、结果、错误码这类低基数枚举，
 * 不把 {@code userId}、会话 ID、查询词放进标签——那会让指标基数随用户量线性膨胀，
 * 最终拖垮注册表。用户维度的排障仍走 {@code ai_invocation_log}。</p>
 *
 * <p><b>可缺失设计</b>：通过 {@link ObjectProvider} 获取注册表，没有 actuator 或测试
 * 上下文时所有方法退化为空操作，不让「少一个指标」阻断对话或向量同步。</p>
 *
 * <p>当前指标清单：</p>
 * <ul>
 *   <li>{@code ai.chat.calls}：按场景/提供方/模型/结果计数的调用量；</li>
 *   <li>{@code ai.chat.duration}：模型调用耗时，含 P50/P95 分位；</li>
 *   <li>{@code ai.chat.tokens}：按场景与类型（input/output/total）累计的 token；</li>
 *   <li>{@code ai.model.attempts}：模型跳尝试次数，按提供方/模型/结果/是否重试区分；</li>
 *   <li>{@code ai.model.circuit.opens}：熔断打开次数；</li>
 *   <li>{@code ai.model.circuit.skips}：因熔断被跳过的调用次数；</li>
 *   <li>{@code ai.model.circuit.storage.failures}：熔断状态存储不可用次数；</li>
 *   <li>{@code ai.quota.rejections}：配额拒绝次数，按 user/scene/global/unavailable 区分；</li>
 *   <li>{@code ai.concurrency.rejections}：并发限流拒绝次数，按 user/global/unavailable 区分；</li>
 *   <li>{@code ai.vector.search.calls} / {@code ai.vector.search.duration} / {@code ai.vector.search.hits}：
 *       向量检索调用量、耗时与命中条数；</li>
 *   <li>{@code ai.vector.sync.calls} / {@code ai.vector.sync.duration}：向量同步结果与耗时；</li>
 *   <li>{@code ai.vector.sync.last.success.epoch.seconds}：最近一次成功同步的时间戳（秒），
 *       用于「向量新鲜度超期」告警；</li>
 *   <li>{@code ai.vector.sync.documents}：最近一次成功同步后集合内应存在的文档数。</li>
 * </ul>
 *
 * @author order-system
 * @date 2026-12-18
 */
@Component
public class AiMetrics {

    /**
     * 日志对象：只在指标登记失败时记录，不影响业务。
     */
    private static final Logger log = LoggerFactory.getLogger(AiMetrics.class);

    /**
     * 结果标签：成功。
     */
    public static final String RESULT_SUCCESS = "success";

    /**
     * 结果标签：失败。
     */
    public static final String RESULT_FAILURE = "failure";

    /**
     * Micrometer 注册表；未引入 actuator 或测试上下文未装配时为空，全部指标退化为空操作。
     */
    private final MeterRegistry registry;

    /**
     * 最近一次成功向量同步的时间戳（秒），由 Gauge 读取。
     */
    private final AtomicLong lastVectorSyncSuccessEpochSeconds = new AtomicLong(0L);

    /**
     * 最近一次成功向量同步后集合内应存在的文档数，由 Gauge 读取。
     */
    private final AtomicLong vectorSyncDocuments = new AtomicLong(0L);

    /**
     * 创建指标组件并登记只读 Gauge。
     *
     * @param registryProvider Micrometer 注册表提供者，可能为空
     */
    public AiMetrics(ObjectProvider<MeterRegistry> registryProvider) {
        this.registry = registryProvider.getIfAvailable();
        if (registry != null) {
            // Gauge 只在构造时登记一次，值由 AtomicLong 提供；后续同步成功时更新数值即可。
            Gauge.builder("ai.vector.sync.last.success.epoch.seconds", lastVectorSyncSuccessEpochSeconds,
                            AtomicLong::get)
                    .description("最近一次菜单向量同步成功的时间戳（epoch 秒）；0 表示本次启动后尚未成功")
                    .register(registry);
            Gauge.builder("ai.vector.sync.documents", vectorSyncDocuments, AtomicLong::get)
                    .description("最近一次成功同步后集合内应存在的文档数")
                    .register(registry);
        }
    }

    /**
     * 记录一次成功的模型调用。
     *
     * @param scene      场景编码
     * @param provider   模型提供方
     * @param model      实际模型名
     * @param usage      token 用量
     * @param durationMs 调用耗时（毫秒）
     */
    public void chatSuccess(String scene, String provider, String model, AiTokenUsage usage, long durationMs) {
        if (registry == null) {
            return;
        }
        try {
            Counter.builder("ai.chat.calls")
                    .description("AI 对话调用次数")
                    // 成功与失败必须使用同一组标签键：Prometheus 对同名指标的标签名一致性有要求，
                    // 成功时 error 固定为 none，失败时填具体错误码。
                    .tags("scene", safe(scene), "provider", safe(provider),
                            "model", safe(model), "result", RESULT_SUCCESS, "error", "none")
                    .register(registry)
                    .increment();
            recordChatDuration(scene, RESULT_SUCCESS, durationMs);
            AiTokenUsage actual = usage == null ? AiTokenUsage.ZERO : usage;
            incrementTokens(scene, "input", actual.inputTokens());
            incrementTokens(scene, "output", actual.outputTokens());
            incrementTokens(scene, "total", actual.totalTokens());
        } catch (RuntimeException exception) {
            // 指标登记属于旁路，任何异常都不能影响已经成功的对话结果。
            log.warn("登记 AI 对话指标失败，scene={}", scene, exception);
        }
    }

    /**
     * 记录一次失败的模型调用。
     *
     * @param scene      场景编码
     * @param provider   模型提供方
     * @param model      模型名
     * @param errorCode  对外错误码，作为低基数标签用于区分失败原因
     * @param durationMs 调用耗时（毫秒）
     */
    public void chatFailure(String scene, String provider, String model, String errorCode, long durationMs) {
        if (registry == null) {
            return;
        }
        try {
            Counter.builder("ai.chat.calls")
                    .description("AI 对话调用次数")
                    .tags("scene", safe(scene), "provider", safe(provider),
                            "model", safe(model), "result", RESULT_FAILURE, "error", safe(errorCode))
                    .register(registry)
                    .increment();
            recordChatDuration(scene, RESULT_FAILURE, durationMs);
        } catch (RuntimeException exception) {
            log.warn("登记 AI 对话失败指标失败，scene={}", scene, exception);
        }
    }

    /**
     * 记录一次配额拒绝。
     *
     * @param scope 拒绝维度：user / scene / global / unavailable
     */
    public void quotaRejected(String scope) {
        incrementQuietly("ai.quota.rejections", "AI 配额拒绝次数（含 Redis 不可用）", scope);
    }

    /**
     * 记录一次并发限流拒绝。
     *
     * @param scope 拒绝维度：user / global / unavailable
     */
    public void concurrencyRejected(String scope) {
        incrementQuietly("ai.concurrency.rejections", "AI 并发限流拒绝次数", scope);
    }

    /**
     * 记录一次模型跳调用尝试。
     *
     * <p>与 {@code ai.chat.calls} 的区别：后者按「一次用户请求」计数，本指标按
     * 「一次实际模型调用」计数。重试与降级会让后者大于前者，两者差值就是重试与
     * 切换备用模型的额外成本。</p>
     *
     * @param provider 提供方
     * @param model    模型名
     * @param success  是否成功
     * @param retry    是否为同跳重试；首次尝试为 false
     */
    public void modelAttempt(String provider, String model, boolean success, boolean retry) {
        if (registry == null) {
            return;
        }
        try {
            Counter.builder("ai.model.attempts")
                    .description("AI 模型跳调用尝试次数")
                    .tags("provider", safe(provider), "model", safe(model),
                            "result", success ? RESULT_SUCCESS : RESULT_FAILURE,
                            "retry", retry ? "true" : "false")
                    .register(registry)
                    .increment();
        } catch (RuntimeException exception) {
            log.warn("登记 AI 模型尝试指标失败，provider={}, model={}", provider, model, exception);
        }
    }

    /**
     * 记录一次熔断打开。
     *
     * @param provider 提供方
     */
    public void circuitOpened(String provider) {
        incrementQuietly("ai.model.circuit.opens", "AI 提供方熔断打开次数", "provider", provider);
    }

    /**
     * 记录一次因熔断被跳过的调用。
     *
     * @param provider 提供方
     */
    public void circuitSkipped(String provider) {
        incrementQuietly("ai.model.circuit.skips", "AI 提供方熔断跳过次数", "provider", provider);
    }

    /**
     * 记录一次熔断状态存储不可用。
     *
     * @param provider 提供方
     */
    public void circuitStorageFailure(String provider) {
        incrementQuietly("ai.model.circuit.storage.failures", "AI 熔断状态存储不可用次数", "provider", provider);
    }

    /**
     * 记录一次向量检索结果。
     *
     * @param api        检索入口：menu / test
     * @param success    是否成功
     * @param durationMs 耗时（毫秒）
     * @param hits       命中条数；失败时传 0
     */
    public void vectorSearchFinished(String api, boolean success, long durationMs, int hits) {
        if (registry == null) {
            return;
        }
        String result = success ? RESULT_SUCCESS : RESULT_FAILURE;
        try {
            Counter.builder("ai.vector.search.calls")
                    .description("AI 向量检索调用次数")
                    .tags("api", safe(api), "result", result)
                    .register(registry)
                    .increment();
            Timer.builder("ai.vector.search.duration")
                    .description("AI 向量检索耗时")
                    .tags("api", safe(api), "result", result)
                    .publishPercentiles(0.5, 0.95)
                    .register(registry)
                    .record(Duration.ofMillis(Math.max(durationMs, 0L)));
            if (success && hits > 0) {
                Counter.builder("ai.vector.search.hits")
                        .description("AI 向量检索命中条数")
                        .tags("api", safe(api))
                        .register(registry)
                        .increment(hits);
            }
        } catch (RuntimeException exception) {
            log.warn("登记 AI 向量检索指标失败，api={}", api, exception);
        }
    }

    /**
     * 记录一次向量同步结果。
     *
     * @param success         是否成功
     * @param durationMs      耗时（毫秒）
     * @param totalDocuments  本次快照应存在的文档数；成功时用于更新新鲜度 Gauge
     */
    public void vectorSyncFinished(boolean success, long durationMs, int totalDocuments) {
        if (registry == null) {
            return;
        }
        String result = success ? RESULT_SUCCESS : RESULT_FAILURE;
        try {
            Counter.builder("ai.vector.sync.calls")
                    .description("菜单向量同步次数")
                    .tags("result", result)
                    .register(registry)
                    .increment();
            Timer.builder("ai.vector.sync.duration")
                    .description("菜单向量同步耗时")
                    .tags("result", result)
                    .publishPercentiles(0.5, 0.95)
                    .register(registry)
                    .record(Duration.ofMillis(Math.max(durationMs, 0L)));
            if (success) {
                // 只有成功同步才推进新鲜度：失败时保留上一次成功时间，告警才能看出「多久没成功了」。
                lastVectorSyncSuccessEpochSeconds.set(System.currentTimeMillis() / 1000L);
                vectorSyncDocuments.set(Math.max(totalDocuments, 0));
            }
        } catch (RuntimeException exception) {
            log.warn("登记 AI 向量同步指标失败", exception);
        }
    }

    /**
     * 记录对话耗时。
     *
     * @param scene      场景编码
     * @param result     结果标签
     * @param durationMs 耗时（毫秒）
     */
    private void recordChatDuration(String scene, String result, long durationMs) {
        Timer.builder("ai.chat.duration")
                .description("AI 模型调用耗时")
                .tags("scene", safe(scene), "result", result)
                .publishPercentiles(0.5, 0.95)
                .register(registry)
                .record(Duration.ofMillis(Math.max(durationMs, 0L)));
    }

    /**
     * 累加指定类型的 token 计数；用量为 0 时不登记，避免产生无意义的 0 值序列。
     *
     * @param scene 场景编码
     * @param type  token 类型：input / output / total
     * @param tokens 数量
     */
    private void incrementTokens(String scene, String type, int tokens) {
        if (tokens <= 0) {
            return;
        }
        Counter.builder("ai.chat.tokens")
                .description("AI 对话消耗的 token 数")
                .tags("scene", safe(scene), "type", type)
                .register(registry)
                .increment(tokens);
    }

    /**
     * 计数器自增并吞掉指标异常。
     *
     * @param name  指标名
     * @param desc  指标说明
     * @param scope 拒绝维度标签
     */
    private void incrementQuietly(String name, String desc, String scope) {
        incrementQuietly(name, desc, "scope", scope);
    }

    /**
     * 计数器自增并吞掉指标异常，使用自定义标签名。
     *
     * @param name     指标名
     * @param desc     指标说明
     * @param tagName  标签名
     * @param tagValue 标签值
     */
    private void incrementQuietly(String name, String desc, String tagName, String tagValue) {
        if (registry == null) {
            return;
        }
        try {
            Counter.builder(name).description(desc).tag(tagName, safe(tagValue))
                    .register(registry).increment();
        } catch (RuntimeException exception) {
            log.warn("登记 AI 指标失败，name={}, {}={}", name, tagName, tagValue, exception);
        }
    }

    /**
     * 保证标签值非空；Micrometer 不接受 null 标签值。
     *
     * @param value 原始标签值
     * @return 非空字符串
     */
    private String safe(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }
}
