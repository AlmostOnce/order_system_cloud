package com.hbue.ordering.ai.config;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.ZoneId;
import java.util.HashSet;
import java.util.Set;

/**
 * AI 服务的业务参数配置，绑定 {@code ai.*} 前缀。
 *
 * <p>这里只放与模型提供方无关的安全、成本与向量同步参数：输入长度上限、手机号脱敏
 * 开关、用户级与全平台级每日 token 配额、配额自然日所用时区，以及菜单向量同步的
 * 批量大小、定时对账周期和检索的 topK/相似度阈值。模型地址、模型名、向量库连接与
 * 集合维度由 Spring AI 自己的 {@code spring.ai.*} 配置负责，不在此重复维护。</p>
 *
 * <p>配额时区固定可配是为了让“每日额度”的跨天边界与部署环境一致：使用
 * {@code Asia/Shanghai} 时，计数 Key 的过期时间取次日零点，不能用 Redis 服务器
 * 所在容器的 UTC 时区推断，否则额度会在北京时间早上八点才重置。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Data
@ConfigurationProperties(prefix = "ai")
public class AiProperties {

    /**
     * 输入防护配置；实例化时给出安全默认值，部署环境只需覆盖需要调整的项。
     */
    private Guard guard = new Guard();

    /**
     * 成本控制配置；所有限额都按单实例共享的 Redis Key 统计，多实例部署同样生效。
     */
    private Quota quota = new Quota();

    /**
     * 菜单向量同步与语义检索参数；默认值适用于本地开发和小规模菜单。
     */
    private Vector vector = new Vector();

    /**
     * 会话记忆参数：控制近 N 轮上下文的装载规模、会话存活期与会话归属属性名。
     */
    private Memory memory = new Memory();

    /**
     * 展示消息投递参数：控制投递扫描节奏、批量大小、重试退避与多实例互斥租约。
     */
    private MessageOutbox messageOutbox = new MessageOutbox();

    /**
     * 模型调用韧性参数：单跳重试、按提供方熔断与整条降级链的总时长预算。
     */
    private Resilience resilience = new Resilience();

    /**
     * 备用模型配置：主模型不可用时按 OpenAI 兼容协议调用第二个端点。
     */
    private Fallback fallback = new Fallback();

    /**
     * 场景级思考模型配置：仅 thinking_enabled=1 的场景优先走 DashScope 推理模型。
     */
    private Thinking thinking = new Thinking();

    /**
     * 只读业务工具配置：开关、每次回答内的调用次数上限与系统提示补充规则。
     */
    private Tools tools = new Tools();

    /**
     * Prompt 启用版本短 TTL 内存缓存时长（秒）；0 表示每次直查数据库。
     *
     * <p>Prompt 正文切换低频，短缓存可显著减少对话热路径上的重复查询；管理端启用新版本后
     * 会在事务提交后主动失效本机缓存，多实例之间最多在 TTL 窗口内收敛。场景启停开关
     * 不走本缓存，确保紧急关闭毫秒生效。</p>
     */
    private int promptCacheTtlSeconds = 30;

    /**
     * 绑定完成后立即校验配置，避免服务启动成功后才在请求路径上才发现非法参数。
     *
     * <p>非法输入长度、非正配额或无效时区都属于配置错误，启动即失败比放行到线上
     * 更安全：否则要么所有请求都被误拒，要么额度 Key 永远不会按预期重置。</p>
     */
    @PostConstruct
    public void validate() {
        if (guard == null || guard.getMaxInputChars() < 1 || guard.getMaxInputChars() > 4000) {
            throw new IllegalArgumentException("ai.guard.max-input-chars 必须在 1~4000 之间");
        }
        if (quota == null || quota.getUserDailyTokens() <= 0 || quota.getGlobalDailyTokens() <= 0) {
            throw new IllegalArgumentException("AI 每日 token 配额必须为正数");
        }
        validateQuotaDetails();
        try {
            // ZoneId.of 在时区名称非法时抛出异常，这里统一包装成可读的启动错误。
            ZoneId.of(quota.getZone());
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("ai.quota.zone 不是合法时区：" + quota.getZone(), exception);
        }
        validateVector();
        validateMemory();
        validateMessageOutbox();
        validateResilience();
        validateFallback();
        validateThinking();
        validateTools();
        if (promptCacheTtlSeconds < 0 || promptCacheTtlSeconds > 300) {
            throw new IllegalArgumentException("ai.prompt-cache-ttl-seconds 必须在 0~300 之间");
        }
    }

    /**
     * 校验只读工具配置。
     *
     * <p>工具调用次数必须有上限：模型可能反复请求同一工具，每次调用都会产生一次
     * 下游请求与一次模型往返。单工具上限限制在 1~10，总调用上限限制在 1~30，
     * 且总上限不小于单工具上限，否则配置本身无法满足。</p>
     */
    private void validateTools() {
        if (tools == null) {
            throw new IllegalArgumentException("ai.tools 配置不能为空");
        }
        if (tools.getMaxCallsPerTool() < 1 || tools.getMaxCallsPerTool() > 10) {
            throw new IllegalArgumentException("ai.tools.max-calls-per-tool 必须在 1~10 之间");
        }
        if (tools.getMaxTotalCalls() < 1 || tools.getMaxTotalCalls() > 30) {
            throw new IllegalArgumentException("ai.tools.max-total-calls 必须在 1~30 之间");
        }
        if (tools.getMaxTotalCalls() < tools.getMaxCallsPerTool()) {
            throw new IllegalArgumentException("ai.tools.max-total-calls 不能小于 max-calls-per-tool");
        }
        if (tools.isEnabled() && (tools.getSystemHint() == null || tools.getSystemHint().isBlank())) {
            throw new IllegalArgumentException("启用 ai.tools 时 system-hint 不能为空");
        }
    }

    /**
     * 校验配额预留与并发控制参数，避免非法值在运行期造成「永远拒绝」或「限流失效」。
     *
     * <p>场景额度必须为正且不大于用户总量：大于用户总量时场景维度永远不会先触发，
     * 配置看起来有约束但实际无效。预留 token 限制在 100~8000：过小会让并发越界幅度
     * 变大，过大则让额度接近上限的用户被过早拒绝。用户并发不得大于全局并发，否则
     * 用户维度先于全局维度失效。槽位存活时长下限 30 秒、上限 600 秒：过短会让仍在
     * 执行的长请求丢失槽位，过长则实例崩溃后长期占用容量。</p>
     */
    private void validateQuotaDetails() {
        if (quota.getSceneDailyTokens() <= 0 || quota.getSceneDailyTokens() > quota.getUserDailyTokens()) {
            throw new IllegalArgumentException(
                    "ai.quota.scene-daily-tokens 必须为正且不大于 user-daily-tokens");
        }
        if (quota.getReservationTokens() < 100 || quota.getReservationTokens() > 8000) {
            throw new IllegalArgumentException("ai.quota.reservation-tokens 必须在 100~8000 之间");
        }
        if (quota.getUserMaxConcurrency() < 1 || quota.getUserMaxConcurrency() > 20) {
            throw new IllegalArgumentException("ai.quota.user-max-concurrency 必须在 1~20 之间");
        }
        if (quota.getGlobalMaxConcurrency() < quota.getUserMaxConcurrency()
                || quota.getGlobalMaxConcurrency() > 100) {
            throw new IllegalArgumentException(
                    "ai.quota.global-max-concurrency 必须不小于用户并发上限且不超过 100");
        }
        if (quota.getConcurrencySlotTtlSeconds() < 30 || quota.getConcurrencySlotTtlSeconds() > 600) {
            throw new IllegalArgumentException("ai.quota.concurrency-slot-ttl-seconds 必须在 30~600 之间");
        }
    }

    /**
     * 校验会话记忆参数，避免非法上下文规模在运行期造成入模超限或会话无法清理。
     *
     * <p>上下文轮数与 token 预算必须为正：轮数决定装载多少轮历史，token 预算决定单次
     * 入模规模，两者为 0 会让历史被整体丢弃，表现为「助手完全不记得上文」。摘要保留
     * 轮数不能大于上下文轮数，否则压缩窗口会覆盖整个历史。会话存活期为 0 或负数会让
     * 会话立即过期，等同于关闭记忆，因此这里要求至少 1 天。</p>
     */
    private void validateMemory() {
        if (memory == null) {
            throw new IllegalArgumentException("ai.memory 配置不能为空");
        }
        if (memory.getContextTurns() < 1 || memory.getContextTurns() > 50) {
            throw new IllegalArgumentException("ai.memory.context-turns 必须在 1~50 之间");
        }
        if (memory.getContextMaxTokens() < 100 || memory.getContextMaxTokens() > 32000) {
            throw new IllegalArgumentException("ai.memory.context-max-tokens 必须在 100~32000 之间");
        }
        if (memory.getSummaryKeepTurns() < 1 || memory.getSummaryKeepTurns() > memory.getContextTurns()) {
            throw new IllegalArgumentException("ai.memory.summary-keep-turns 必须在 1 与 context-turns 之间");
        }
        if (memory.getSessionTtlDays() < 1 || memory.getSessionTtlDays() > 365) {
            throw new IllegalArgumentException("ai.memory.session-ttl-days 必须在 1~365 之间");
        }
        if (memory.getUserIdAttribute() == null || memory.getUserIdAttribute().isBlank()) {
            throw new IllegalArgumentException("ai.memory.user-id-attribute 不能为空");
        }
        validateCompaction();
        validateLongTerm();
    }

    /**
     * 校验 L3 长期偏好记忆配置，防止误配造成未授权开放、召回超预算或留存期失控。
     *
     * <p>L3-C1 要求白名单灰度：{@code enabled=true} 时必须显式给出至少一个合法用户编号，
     * 未给白名单时直接拒绝启动，避免部署时误把功能全量开放给全部 CUSTOMER。召回参数
     * 按 L3-D2 硬约束：topK 不超过 3、相似度阈值不低于 0.35、单条正文不超过 120 字；
     * 过期天数按 L3-C6 默认 90 天且不续期。集合名只允许 Milvus 合法标识符。</p>
     */
    private void validateLongTerm() {
        Memory.LongTerm longTerm = memory.getLongTerm();
        if (longTerm == null) {
            throw new IllegalArgumentException("ai.memory.long-term 配置不能为空");
        }
        if (longTerm.getCollectionName() == null
                || !longTerm.getCollectionName().matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("ai.memory.long-term.collection-name 必须是合法 Milvus 集合名");
        }
        if (longTerm.getTopK() < 1 || longTerm.getTopK() > 3) {
            throw new IllegalArgumentException("ai.memory.long-term.top-k 必须在 1~3 之间");
        }
        if (!Double.isFinite(longTerm.getMinSimilarity())
                || longTerm.getMinSimilarity() < 0.35 || longTerm.getMinSimilarity() > 1.0) {
            throw new IllegalArgumentException("ai.memory.long-term.min-similarity 必须在 0.35~1 之间");
        }
        if (longTerm.getTtlDays() < 1 || longTerm.getTtlDays() > 365) {
            throw new IllegalArgumentException("ai.memory.long-term.ttl-days 必须在 1~365 之间");
        }
        if (longTerm.getMaxContentChars() < 20 || longTerm.getMaxContentChars() > 120) {
            throw new IllegalArgumentException("ai.memory.long-term.max-content-chars 必须在 20~120 之间");
        }
        if (longTerm.getCleanupBatchSize() < 1 || longTerm.getCleanupBatchSize() > 1000) {
            throw new IllegalArgumentException("ai.memory.long-term.cleanup-batch-size 必须在 1~1000 之间");
        }
        if (longTerm.getLockLeaseSeconds() < 5 || longTerm.getLockLeaseSeconds() > 600) {
            throw new IllegalArgumentException("ai.memory.long-term.lock-lease-seconds 必须在 5~600 之间");
        }
        if (longTerm.getDeletionRetryIntervalMs() < 10000 || longTerm.getDeletionRetryIntervalMs() > 3600000) {
            throw new IllegalArgumentException("ai.memory.long-term.deletion-retry-interval-ms 必须在 10000~3600000 之间");
        }
        if (longTerm.getCleanupCron() == null || longTerm.getCleanupCron().isBlank()) {
            throw new IllegalArgumentException("ai.memory.long-term.cleanup-cron 不能为空");
        }
        if (longTerm.isEnabled()) {
            try {
                if (longTerm.parseAllowedUserIds().isEmpty()) {
                    throw new IllegalArgumentException(
                            "启用 ai.memory.long-term 时 allowed-user-ids 不能为空（白名单灰度）");
                }
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException("ai.memory.long-term.allowed-user-ids 含非法用户编号");
            }
        }
    }

    /**
     * 校验会话压缩参数，避免非法退避与队列参数在运行期造成压缩风暴或永不重试。
     *
     * <p>失败上限在 1~10 之间：过小会让下游一次抖动就停写历史，过大则失去意义。
     * 重试间隔下限 1 秒，防止故障期间把模型打爆；冷却时长必须不小于重试间隔，
     * 否则冷却刚结束就立刻再次进入退避，实际上等于停用。队列容量上限 1000，
     * 防止积压过多任务在恢复瞬间集中触发模型调用。</p>
     */
    private void validateCompaction() {
        Memory.Compaction compaction = memory.getCompaction();
        if (compaction == null) {
            throw new IllegalArgumentException("ai.memory.compaction 配置不能为空");
        }
        if (compaction.getMaxConsecutiveFailures() < 1 || compaction.getMaxConsecutiveFailures() > 10) {
            throw new IllegalArgumentException("ai.memory.compaction.max-consecutive-failures 必须在 1~10 之间");
        }
        if (compaction.getRetryDelayMs() < 1000 || compaction.getRetryDelayMs() > 600000) {
            throw new IllegalArgumentException("ai.memory.compaction.retry-delay-ms 必须在 1000~600000 之间");
        }
        if (compaction.getRecoveryCooldownMs() < compaction.getRetryDelayMs()
                || compaction.getRecoveryCooldownMs() > 86400000) {
            throw new IllegalArgumentException("ai.memory.compaction.recovery-cooldown-ms 必须不小于重试间隔且不超过 86400000");
        }
        if (compaction.getQueueCapacity() < 1 || compaction.getQueueCapacity() > 1000) {
            throw new IllegalArgumentException("ai.memory.compaction.queue-capacity 必须在 1~1000 之间");
        }
    }

    /**
     * 校验展示消息投递参数，避免非法节奏在运行期造成漏投或雪崩式重试。
     *
     * <p>批量上限 100 是为了控制单批耗时不超过互斥租约；扫描间隔下限 500 毫秒是为
     * 了避免空转压垮数据库；退避基准间隔不得小于 1 秒，否则下游故障时重试会变成
     * 打垮下游的循环；上限间隔必须不小于基准间隔，否则退避会退化成固定高频重试。
     * 租约时长下限 10 秒保证不会刚抢到锁就过期，上限 1 小时防止异常退出后长期阻塞。</p>
     */
    private void validateMessageOutbox() {
        if (messageOutbox == null) {
            throw new IllegalArgumentException("ai.message-outbox 配置不能为空");
        }
        if (messageOutbox.getBatchSize() < 1 || messageOutbox.getBatchSize() > 100) {
            throw new IllegalArgumentException("ai.message-outbox.batch-size 必须在 1~100 之间");
        }
        if (messageOutbox.getScanIntervalMs() < 500 || messageOutbox.getScanIntervalMs() > 60000) {
            throw new IllegalArgumentException("ai.message-outbox.scan-interval-ms 必须在 500~60000 之间");
        }
        if (messageOutbox.getMaxAttempts() < 1 || messageOutbox.getMaxAttempts() > 100) {
            throw new IllegalArgumentException("ai.message-outbox.max-attempts 必须在 1~100 之间");
        }
        if (messageOutbox.getBaseRetryDelayMs() < 1000 || messageOutbox.getBaseRetryDelayMs() > 600000) {
            throw new IllegalArgumentException("ai.message-outbox.base-retry-delay-ms 必须在 1000~600000 之间");
        }
        if (messageOutbox.getMaxRetryDelayMs() < messageOutbox.getBaseRetryDelayMs()
                || messageOutbox.getMaxRetryDelayMs() > 3600000) {
            throw new IllegalArgumentException("ai.message-outbox.max-retry-delay-ms 必须不小于基准间隔且不超过 3600000");
        }
        if (messageOutbox.getLockLeaseSeconds() < 10 || messageOutbox.getLockLeaseSeconds() > 3600) {
            throw new IllegalArgumentException("ai.message-outbox.lock-lease-seconds 必须在 10~3600 之间");
        }
    }

    /**
     * 校验重试与熔断参数，避免保护机制被错误配置成故障放大器。
     *
     * <p>单跳尝试次数上限 3：上游持续故障时继续重试只会放大等待与重复计费；退避上限
     * 5 秒，避免重试把用户请求拖过网关超时。总预算必须大于单次调用超时，否则第一次
     * 尝试结束后就不会再有任何重试机会。熔断阈值上限 20，过大会让故障提供方被持续
     * 打到；冷却时长上限 10 分钟，过短则熔断形同虚设。半开探测租约必须短于冷却时长，
     * 否则探测请求还没结束，租约就覆盖了下一个冷却窗口。</p>
     */
    private void validateResilience() {
        if (resilience == null) {
            throw new IllegalArgumentException("ai.resilience 配置不能为空");
        }
        if (resilience.getMaxAttemptsPerHop() < 1 || resilience.getMaxAttemptsPerHop() > 3) {
            throw new IllegalArgumentException("ai.resilience.max-attempts-per-hop 必须在 1~3 之间");
        }
        if (resilience.getRetryBackoffMs() < 0 || resilience.getRetryBackoffMs() > 5000) {
            throw new IllegalArgumentException("ai.resilience.retry-backoff-ms 必须在 0~5000 之间");
        }
        if (resilience.getTotalTimeoutMs() < 5000 || resilience.getTotalTimeoutMs() > 600000) {
            throw new IllegalArgumentException("ai.resilience.total-timeout-ms 必须在 5000~600000 之间");
        }
        if (resilience.getFailureThreshold() < 1 || resilience.getFailureThreshold() > 20) {
            throw new IllegalArgumentException("ai.resilience.failure-threshold 必须在 1~20 之间");
        }
        if (resilience.getOpenCooldownMs() < 1000 || resilience.getOpenCooldownMs() > 600000) {
            throw new IllegalArgumentException("ai.resilience.open-cooldown-ms 必须在 1000~600000 之间");
        }
        if (resilience.getHalfOpenProbeTtlSeconds() < 5 || resilience.getHalfOpenProbeTtlSeconds() > 300) {
            throw new IllegalArgumentException("ai.resilience.half-open-probe-ttl-seconds 必须在 5~300 之间");
        }
        if (resilience.getHalfOpenProbeTtlSeconds() * 1000L > resilience.getOpenCooldownMs()) {
            throw new IllegalArgumentException(
                    "ai.resilience.half-open-probe-ttl-seconds 不能大于 open-cooldown-ms");
        }
    }

    /**
     * 校验备用模型配置，避免备用链在真正需要降级时才发现不可用。
     *
     * <p>启用时必须同时提供 base-url、api-key 与 model：缺任何一项都会在第一次降级时
     * 才暴露成调用失败，备用链等于形同虚设。超时限制在 1~120 秒，避免备用端点的慢响应
     * 把整条链拖过总预算。未启用时不校验其余字段，便于保留占位配置而不用填写密钥。</p>
     */
    private void validateFallback() {
        if (fallback == null) {
            throw new IllegalArgumentException("ai.fallback 配置不能为空");
        }
        if (!fallback.isEnabled()) {
            return;
        }
        if (fallback.getProviderName() == null || fallback.getProviderName().isBlank()) {
            throw new IllegalArgumentException("ai.fallback.provider-name 不能为空");
        }
        if (fallback.getBaseUrl() == null || fallback.getBaseUrl().isBlank()
                || fallback.getApiKey() == null || fallback.getApiKey().isBlank()
                || fallback.getModel() == null || fallback.getModel().isBlank()) {
            throw new IllegalArgumentException("启用 ai.fallback 时必须配置 base-url、api-key 与 model");
        }
        if (fallback.getTimeoutMs() < 1000 || fallback.getTimeoutMs() > 120000) {
            throw new IllegalArgumentException("ai.fallback.timeout-ms 必须在 1000~120000 之间");
        }
    }

    /**
     * 校验场景级思考模型配置。
     *
     * <p>思考模型默认关闭：关闭时不做任何校验，也不要求密钥，本地单模型启动不受影响。
     * 开启时必须提供独立的提供方标识（避免与主/备模型的熔断状态混用）、OpenAI 兼容端点、
     * 密钥与模型名，且思考调用超时需在合理区间内。思考模型与备用模型一样走公网，
     * 密钥只从环境变量注入，不写入配置文件。</p>
     */
    private void validateThinking() {
        if (thinking == null) {
            throw new IllegalArgumentException("ai.thinking 配置不能为空");
        }
        if (!thinking.isEnabled()) {
            return;
        }
        if (thinking.getProviderName() == null || thinking.getProviderName().isBlank()) {
            throw new IllegalArgumentException("ai.thinking.provider-name 不能为空");
        }
        if (thinking.getBaseUrl() == null || thinking.getBaseUrl().isBlank()
                || thinking.getApiKey() == null || thinking.getApiKey().isBlank()
                || thinking.getModel() == null || thinking.getModel().isBlank()) {
            throw new IllegalArgumentException("启用 ai.thinking 时必须配置 base-url、api-key 与 model");
        }
        if (thinking.getTimeoutMs() < 1000 || thinking.getTimeoutMs() > 180000) {
            throw new IllegalArgumentException("ai.thinking.timeout-ms 必须在 1000~180000 之间");
        }
    }

    /**
     * 校验向量同步与检索参数，避免非法 topK、阈值或批量大小在运行期造成越界请求。
     *
     * <p>批量大小限制在 1~256：过大时单次 embedding 请求携带的文本可能超过本地
     * Ollama 的请求体或超时限制；过小则显著增加往返次数。锁租约下限 10 秒是为
     * 避免刚抢到锁就过期；上限 1 小时防止异常退出后同步长期被阻塞。</p>
     */
    private void validateVector() {
        if (vector == null || vector.getMenu() == null || vector.getSearch() == null) {
            throw new IllegalArgumentException("ai.vector 配置不能为空");
        }
        Menu menu = vector.getMenu();
        if (menu.getBatchSize() < 1 || menu.getBatchSize() > 256) {
            throw new IllegalArgumentException("ai.vector.menu.batch-size 必须在 1~256 之间");
        }
        if (menu.getLockLeaseSeconds() < 10 || menu.getLockLeaseSeconds() > 3600) {
            throw new IllegalArgumentException("ai.vector.menu.lock-lease-seconds 必须在 10~3600 之间");
        }
        // 增量租约上限压到 600 秒：它本该远短于全量，配得过大等于让一次窗口刷新
        // 长时间占住同一把锁，把每日对账挡在门外。
        if (menu.getIncrementalLockLeaseSeconds() < 5 || menu.getIncrementalLockLeaseSeconds() > 600) {
            throw new IllegalArgumentException(
                    "ai.vector.menu.incremental-lock-lease-seconds 必须在 5~600 之间");
        }
        if (menu.getBootstrapInitialDelayMs() < 0 || menu.getBootstrapRetryDelayMs() < 1000) {
            throw new IllegalArgumentException(
                    "ai.vector.menu.bootstrap-initial-delay-ms 不能为负且 bootstrap-retry-delay-ms 至少为 1000");
        }
        if (menu.getReconcileCron() == null || menu.getReconcileCron().isBlank()) {
            throw new IllegalArgumentException("ai.vector.menu.reconcile-cron 不能为空");
        }
        Search search = vector.getSearch();
        if (search.getMaxTopK() < 1 || search.getMaxTopK() > 100) {
            throw new IllegalArgumentException("ai.vector.search.max-top-k 必须在 1~100 之间");
        }
        if (search.getDefaultTopK() < 1 || search.getDefaultTopK() > search.getMaxTopK()) {
            throw new IllegalArgumentException(
                    "ai.vector.search.default-top-k 必须在 1 与 max-top-k 之间");
        }
        if (Double.isNaN(search.getMinSimilarity()) || search.getMinSimilarity() < 0.0
                || search.getMinSimilarity() > 1.0) {
            throw new IllegalArgumentException("ai.vector.search.min-similarity 必须在 0~1 之间");
        }
        if (search.getMaxQueryChars() < 1 || search.getMaxQueryChars() > 2000) {
            throw new IllegalArgumentException("ai.vector.search.max-query-chars 必须在 1~2000 之间");
        }
    }

    /**
     * 模型输入防护参数。
     */
    @Data
    public static class Guard {

        /**
         * 单次请求允许的最大用户输入字符数（按 Unicode 码点计数，避免中文与 emoji 被
         * 错误按 UTF-16 长度截断）。超过此长度直接拒绝，不调用模型。
         */
        private int maxInputChars = 500;

        /**
         * 是否在发送给模型前对输入中的中国大陆手机号做掩码处理。
         *
         * <p>默认开启。模型日志和外部模型调用的隐私面因此缩小；如某场景确需完整号码，
         * 应由业务侧先取得授权并单独评估，不应在全局关掉此开关。</p>
         */
        private boolean maskPhone = true;
    }

    /**
     * token 配额与并发控制参数。
     *
     * <p>token 用量按模型返回的 Usage 记账，但调用前先按配置的预估值做原子预留：
     * 预留同时计入「用户 + 场景」「用户总量」「全局总量」三个计数，任一超限即拒绝；
     * 调用完成后按实际用量校正（多退少补），失败调用释放预留。这样并发窗口内也不
     * 会越界太多，最多越界「实际用量 - 预估值」的单次差额。</p>
     *
     * <p>并发上限按「在途模型请求数」统计，用户级与全局级同时生效，超出直接拒绝
     * 而不排队：本地 Ollama 是单实例，排队只会把所有请求一起拖慢。</p>
     */
    @Data
    public static class Quota {

        /**
         * 单个用户每个自然日允许消耗的 token 总数（跨场景的用户级兜底）。
         */
        private long userDailyTokens = 20_000L;

        /**
         * 单个用户单个场景每个自然日允许消耗的 token 总数。
         *
         * <p>防止某个重场景（例如长文档总结）挤占同一用户的其它轻场景额度；
         * 它不能大于用户总量，否则永远不生效，反而让配置看起来有约束。</p>
         */
        private long sceneDailyTokens = 15_000L;

        /**
         * 全平台每个自然日允许消耗的 token 总数，用于兜底成本上限。
         */
        private long globalDailyTokens = 5_000_000L;

        /**
         * 单次模型调用前预留的 token 数（估算值）。
         *
         * <p>预留值不追求精确：偏大能让并发更保守，但会让接近上限的用户提前被拒；
         * 偏小则放大并发越界幅度。默认 800 覆盖一次常规单轮问答，调用后按实际用量校正。</p>
         */
        private int reservationTokens = 800;

        /**
         * 单用户同时在途的模型请求上限。
         *
         * <p>默认 1：单轮对话是同步调用，同一用户并发提问只会争抢同一个本地模型实例。
         * 用户级槽位与全局槽位同时占用，任一超限都返回「繁忙」。</p>
         */
        private int userMaxConcurrency = 1;

        /**
         * 全平台同时在途的模型请求上限。
         *
         * <p>默认 4：本地 Ollama 单实例在并发压测下延迟增长很快，超过后请求排队等待
         * 只会拖垮所有人；宁可快速失败让调用方走非 AI 路径。</p>
         */
        private int globalMaxConcurrency = 4;

        /**
         * 并发槽位的存活时长（秒）。
         *
         * <p>槽位写入 Redis 有序集合并按到期分数清理：实例崩溃没来得及释放时，槽位
         * 最多占用该时长后自动作废。取值必须大于一次模型调用的最大耗时（含超时）。</p>
         */
        private int concurrencySlotTtlSeconds = 180;

        /**
         * 计算自然日边界的时区，默认按北京时间跨天。
         */
        private String zone = "Asia/Shanghai";
    }

    /**
     * 向量入库与语义检索参数集合。
     */
    @Data
    public static class Vector {

        /**
         * 菜单向量同步参数。
         */
        private Menu menu = new Menu();

        /**
         * 菜单语义检索参数。
         */
        private Search search = new Search();
    }

    /**
     * 菜单向量同步参数。
     *
     * <p>同步是幂等的全量差量对账：读取 product-service 当前可检索菜品快照，与
     * {@code ai_vector_document} 登记表对比后只对新增/变更文档调用 embedding。启动
     * 后先尝试一次，失败按 {@code bootstrap-retry-delay-ms} 重试；之后按 cron 定时
     * 对账。手动接口与定时任务共用同一把 Redis 租约，多实例部署时同一时刻只有一个
     * 实例执行同步，避免并发删除/写入同一批 Milvus 主键。</p>
     */
    @Data
    public static class Menu {

        /**
         * 是否在服务启动后自动执行一次菜单向量同步。
         *
         * <p>默认开启，便于本地和开发环境自动建好菜品向量；生产可关闭后改由运维在
         * 发布流程中显式调用同步接口。关闭后定时对账仍按 cron 执行。</p>
         */
        private boolean bootstrapEnabled = true;

        /**
         * 启动后首次尝试同步的延迟（毫秒）；留出服务注册与依赖就绪时间。
         */
        private long bootstrapInitialDelayMs = 10000L;

        /**
         * 启动同步失败后的重试间隔（毫秒）；成功后不再重试，直到下次 cron 对账。
         */
        private long bootstrapRetryDelayMs = 60000L;

        /**
         * 定时全量差量对账的 cron 表达式（Spring 6 段：秒 分 时 日 月 周）。
         */
        private String reconcileCron = "0 10 4 * * *";

        /**
         * 单次调用 embedding 并写入 Milvus 的文档数。
         *
         * <p>本地 Ollama 对批量文本会逐条计算向量，批量越大单次 HTTP 等待越久；
         * 16 在往返次数与单次超时之间折中。中途失败时已成功批次保留登记，下一轮
         * 只补未完成的文档。</p>
         */
        private int batchSize = 16;

        /**
         * 同步互斥租约时长（秒）。
         *
         * <p>基于 Redis SET NX EX 的固定租约，不自动续期，必须覆盖一次全量同步的
         * 最长耗时；超时后租约自动释放，避免持锁实例崩溃导致同步永久停摆。同步本身
         * 幂等，即使租约过期后另一实例并行执行，也不会产生重复主键或残留旧向量。</p>
         */
        private int lockLeaseSeconds = 600;

        /**
         * 增量同步（窗口级 / 菜品级）使用的租约时长（秒）。
         *
         * <p>增量与全量共用同一把锁键 {@code ai-vector-menu-sync}，靠 TTL 区分场景：
         * 增量只处理一个窗口或一个菜品，耗时远小于全量，若沿用全量的 600 秒，一次慢
         * 刷新就会把每日全量对账挡在门外。20 秒覆盖一次窗口级 embedding 的最长耗时；
         * 超时后租约自动释放，即使增量异常中断也不会留下长期占用的锁。同步本身幂等，
         * 租约提前过期导致的并发执行不会产生重复主键或残留旧向量。</p>
         */
        private int incrementalLockLeaseSeconds = 20;
    }

    /**
     * 会话记忆参数。
     *
     * <p>会话上下文属于 AI 领域的状态：会话表建在 {@code ai_db}，由 ai-service 独占，
     * 模型上下文与用户可见消息分开存放。用户可见消息仍写 {@code notification_db} 的
     * 聊天通道，两侧通过同一个会话 UUID 关联，映射规则见记忆方案文档 §4.6。</p>
     */
    @Data
    public static class Memory {

        /**
         * 是否启用会话记忆。
         *
         * <p>关闭后对话退化为无上下文单轮问答：仍然可以正常回答，只是不会装载历史，
         * 也不会写入会话事件。用于在记忆相关依赖或存储异常时快速降级。</p>
         */
        private boolean enabled = true;

        /**
         * 装载历史的轮数上限。
         *
         * <p>一轮为「一次用户提问 + 一次模型回答」。该值同时是压缩的触发阈值：超过
         * 轮数后由压缩策略把更早的历史折成摘要，避免入模规模随会话长度无限增长。</p>
         */
        private int contextTurns = 6;

        /**
         * 单次入模历史的 token 预算（估算值）。
         *
         * <p>系统指令与本轮输入不占此预算。预算只约束历史，保证本轮问题一定进入模型。</p>
         */
        private int contextMaxTokens = 1200;

        /**
         * 压缩后保留原文的轮数。
         *
         * <p>窗口内的消息保持原文，窗口外的消息被压缩成摘要事件。取值必须小于等于
         * {@code contextTurns}，否则窗口会覆盖全部历史。</p>
         */
        private int summaryKeepTurns = 4;

        /**
         * 会话存活天数。
         *
         * <p>到期后会话不再装载历史，并由清理任务删除会话、事件与索引行。正文只保留
         * 有限时间，与数据留存策略保持一致；生产环境应按合规要求调整。</p>
         */
        private int sessionTtlDays = 7;

        /**
         * 会话归属属性的名称。
         *
         * <p>写入会话元数据并建立索引，用于「按用户查会话」与注销清理。属性名同时是
         * Milvus 与关系库之外的隔离依据，改名会导致历史会话查不到归属信息。</p>
         */
        private String userIdAttribute = "user_id";

        /**
         * 会话压缩参数。
         */
        private Compaction compaction = new Compaction();

        /**
         * L3 跨会话长期偏好语义记忆参数。
         *
         * <p>默认关闭，且开启后必须配置白名单用户编号做灰度；长期记忆与 L1 会话（7 天）
         * 和 L2 画像（订单派生、7 天）完全分离：只有用户显式表达并确认的偏好才写入，
         * 固定 90 天过期不续期，召回失败静默跳过，绝不阻断主对话链路。</p>
         */
        private LongTerm longTerm = new LongTerm();

        /**
         * 会话压缩参数。
         *
         * <p>压缩把更早的对话折成摘要，窗口内保留原文。摘要由模型生成，因此压缩是一次
         * 额外的模型调用：它不计入用户配额，只按独立场景码写调用审计。</p>
         */
        @Data
        public static class Compaction {

            /**
             * 是否启用会话压缩。
             *
             * <p>关闭后不生成摘要，历史只按轮数与 token 预算截断。上下文规模仍然有界，
             * 只是更早的内容会直接丢失而不是被摘要保留。</p>
             */
            private boolean enabled = true;

            /**
             * 连续压缩失败多少次后暂停写入历史。
             *
             * <p>达到上限后不再往事件表追加新事件，避免下游故障期间事件表无限膨胀。
             * 暂停期间对话照常回答，只是不再被记住；冷却结束后自动恢复。</p>
             */
            private int maxConsecutiveFailures = 3;

            /**
             * 压缩失败后的重试间隔（毫秒）。
             *
             * <p>失败后按此间隔退避，避免每轮对话都去调用一次注定失败的模型。</p>
             */
            private long retryDelayMs = 60000;

            /**
             * 暂停写入历史后的冷却时长（毫秒）。
             *
             * <p>冷却结束后解除暂停并重新尝试压缩，成功后完全恢复。这是自愈窗口，
             * 不需要人工干预。</p>
             */
            private long recoveryCooldownMs = 1800000;

            /**
             * 异步压缩队列容量。
             *
             * <p>队列满时丢弃本轮压缩任务：压缩是尽力而为的维护动作，丢弃不影响对话，
             * 下一轮对话会再次触发。</p>
             */
            private int queueCapacity = 64;
        }

        /**
         * L3 跨会话长期偏好语义记忆配置（{@code ai.memory.long-term.*}）。
         *
         * <p>写入只允许显式表达与用户确认（禁止模型自动推断）；存储使用独立 Milvus 集合
         * 与独立台账表，召回强制按登录用户编号过滤。所有阈值在启动时校验，非法值拒绝启动。</p>
         */
        @Data
        public static class LongTerm {

            /**
             * 功能总开关，默认关闭。
             *
             * <p>L3-C1 要求先白名单灰度：即使打开本开关，也只有 {@code allowedUserIds}
             * 中的用户能写入与召回；未开启时写入接口返回功能未开启，召回直接跳过。</p>
             */
            private boolean enabled = false;

            /**
             * 灰度白名单用户编号，逗号或空白分隔。
             *
             * <p>开启功能时必填且至少包含一个正数编号；召回与写入都只放行白名单内用户，
             * 未命中按「功能未开启」处理，不向调用方暴露白名单细节。</p>
             */
            private String allowedUserIds = "";

            /** 独立 Milvus 集合名，必须与菜单、知识库、工单集合互不相同。 */
            private String collectionName = "ai_user_memory_v1";

            /** 单次召回最多返回条数，硬上限 3，避免历史偏好压过当轮用户表达。 */
            private int topK = 3;

            /** COSINE 相似度阈值，硬下限 0.35，低于该值的候选不召回。 */
            private double minSimilarity = 0.35;

            /** 固定过期天数，默认 90 天，不随召回续期（L3-C6）。 */
            private int ttlDays = 90;

            /** 单条记忆正文最大码点数，上限 120 字（L3-D2）。 */
            private int maxContentChars = 120;

            /** 过期清理单批处理行数，控制单次任务占用数据库与向量库的时间。 */
            private int cleanupBatchSize = 200;

            /** 过期清理任务 cron，默认每天 03:50，避开画像与会话清理时段。 */
            private String cleanupCron = "0 50 3 * * *";

            /** 清理任务与删除重试任务的 Redis 租约时长（秒）。 */
            private long lockLeaseSeconds = 30;

            /** 账号注销删除失败后的重试任务间隔（毫秒），默认 60 秒。 */
            private long deletionRetryIntervalMs = 60000;

            /**
             * 解析白名单用户编号集合；空串返回空集合，非法编号抛出 {@link NumberFormatException}。
             *
             * <p>解析结果只包含正数编号，忽略空白片段。调用方在启动校验时依赖异常拒绝非法配置，
             * 运行期 {@link #allows(long)} 则把异常按未授权处理（失败关闭）。</p>
             *
             * @return 白名单用户编号集合
             */
            public Set<Long> parseAllowedUserIds() {
                Set<Long> result = new HashSet<>();
                if (allowedUserIds == null || allowedUserIds.isBlank()) {
                    return result;
                }
                for (String part : allowedUserIds.split("[,，\\s]+")) {
                    if (part.isBlank()) {
                        continue;
                    }
                    long id = Long.parseLong(part.trim());
                    if (id > 0) {
                        result.add(id);
                    }
                }
                return result;
            }

            /**
             * 判断指定用户是否被允许使用长期记忆。
             *
             * <p>功能关闭、用户编号非正、白名单为空或解析异常一律返回 false，宁可拒绝也不放开。</p>
             *
             * @param userId 当前登录用户内部编号
             * @return 功能开启且用户在白名单内时返回 true
             */
            public boolean allows(long userId) {
                if (!enabled || userId <= 0) {
                    return false;
                }
                try {
                    return parseAllowedUserIds().contains(userId);
                } catch (NumberFormatException exception) {
                    return false;
                }
            }
        }
    }

    /**
     * 展示消息投递参数。
     *
     * <p>模型回答返回后只入队，真正的落库由投递任务异步完成。这里控制投递节奏、
     * 批量大小与重试策略：展示消息晚几十秒到达不影响体验，但必须有上限，避免下游
     * 长期故障时无限重试。</p>
     */
    @Data
    public static class MessageOutbox {

        /**
         * 是否启用展示消息投递。
         *
         * <p>关闭后模型回答照常返回，只是不再产生消息页记录。用于在通知侧不可用时
         * 快速止血，同时保留对话能力。</p>
         */
        private boolean enabled = true;

        /**
         * 单批投递的最大任务数。
         *
         * <p>一批一次投递完，批内顺序即会话内的消息顺序。批量过大时单批耗时变长，
         * 可能超过互斥租约时长；过小则投递跟不上回答速度。</p>
         */
        private int batchSize = 20;

        /**
         * 扫描间隔（毫秒）。
         *
         * <p>两轮扫描之间的等待时间。展示消息允许稍晚到达，因此不需要很短；间隔
         * 太短会增加数据库扫描压力。</p>
         */
        private long scanIntervalMs = 3000;

        /**
         * 单条任务的最大尝试次数。
         *
         * <p>达到上限后不再被扫描，记录留在投递表里等待人工排查。次数过小会让下游
         * 短暂抖动直接变成丢消息。</p>
         */
        private int maxAttempts = 10;

        /**
         * 重试退避的基准间隔（毫秒）。
         *
         * <p>按尝试次数指数增长：第一次失败等待基准间隔，第二次翻倍，以此类推。</p>
         */
        private long baseRetryDelayMs = 5000;

        /**
         * 重试退避的间隔上限（毫秒）。
         *
         * <p>指数增长必须有上限，否则重试间隔会超过消息本身的留存价值。</p>
         */
        private long maxRetryDelayMs = 300000;

        /**
         * 多实例投递互斥租约时长（秒）。
         *
         * <p>同一时刻只有一个实例在投递，这是会话内消息顺序在多实例下成立的前提。
         * 租约不自动续期，必须覆盖单批投递的最长耗时。</p>
         */
        private int lockLeaseSeconds = 60;
    }

    /**
     * 只读业务工具配置。
     *
     * <p>工具全部为只读查询，并以当前登录用户身份透传令牌执行；模型只在服务端登记的
     * 工具清单内选择，不能指定用户 ID 或任意下游地址。</p>
     */
    @Data
    public static class Tools {

        /**
         * 是否向对话提供只读业务工具；关闭后模型只能回答通用问题与已有向量检索。
         */
        private boolean enabled = true;

        /**
         * 单个工具在一次回答内允许被调用的次数上限（含首次）。
         */
        private int maxCallsPerTool = 2;

        /**
         * 一次回答内所有工具调用合计的次数上限。
         */
        private int maxTotalCalls = 5;

        /**
         * 附加到系统提示后的工具使用规则。
         *
         * <p>明确三件事：实时数据必须先查工具、工具结果是唯一事实来源、工具失败时
         * 如实说明。Prompt 模板版本由管理接口维护，这段规则随代码发布而不是库数据。</p>
         */
        private String systemHint = "你可以调用只读业务工具查询当前用户的实时数据。涉及菜单推荐、窗口营业状态、购物车、优惠券或本人订单的问题，必须先调用相应工具，并以工具返回的数据为唯一事实来源；不得编造价格、库存、营业状态、优惠资格或订单状态。工具没有返回结果或调用失败时，直接说明暂时无法查询，不要猜测。工具不能执行下单、支付、退款或任何修改操作。";
    }

    /**
     * 菜单语义检索参数。
     */
    @Data
    public static class Search {

        /**
         * 请求未指定 topK 时的默认返回条数。
         */
        private int defaultTopK = 8;

        /**
         * 单次请求允许的最大 topK；超过直接拒绝，防止拉取过多候选放大延迟。
         */
        private int maxTopK = 20;

        /**
         * 默认最低相似度阈值（COSINE 相似度，范围 0~1）。
         *
         * <p>0.25 是偏宽松的召回下限：当前 1024 维中文 embedding 对短查询的相似度
         * 分布较分散，阈值过高会把合理结果过滤掉；业务侧应把该接口当候选召回，
         * 不当作精确匹配。</p>
         */
        private double minSimilarity = 0.25;

        /**
         * 查询词最大字符数（按码点计数），与输入防护保持一致的边界思路。
         */
        private int maxQueryChars = 200;
    }

    /**
     * 模型调用韧性参数。
     *
     * <p>重试只针对可归类的瞬时失败（连接失败、超时、429/5xx），且受整条链的总时长
     * 预算约束；参数错误、鉴权失败等非瞬时失败不重试。熔断按提供方维度计数，状态存
     * Redis，多实例共享同一份判断。</p>
     */
    @Data
    public static class Resilience {

        /**
         * 重试与熔断总开关。
         *
         * <p>关闭后每个跳只尝试一次且不再熔断，但备用链仍然生效；用于在保护机制本身
         * 出现异常时快速退回「直连主模型」的行为。</p>
         */
        private boolean enabled = true;

        /**
         * 单个模型跳遇到瞬时失败时的最大尝试次数（含首次）。
         */
        private int maxAttemptsPerHop = 2;

        /**
         * 同一跳两次尝试之间的固定退避（毫秒）。
         *
         * <p>固定退避而不是指数退避：单跳最多尝试 3 次，指数增长没有必要，固定小退避
         * 更容易控制总耗时。</p>
         */
        private long retryBackoffMs = 300;

        /**
         * 整条降级链的总时长预算（毫秒）。
         *
         * <p>每发起一次新尝试前检查是否已超预算，超过后不再打向任何提供方。预算不是
         * 硬中断：已经发出的调用仍由各提供方自己的超时控制。</p>
         */
        private long totalTimeoutMs = 120000;

        /**
         * 连续失败多少次后打开熔断。
         */
        private int failureThreshold = 3;

        /**
         * 熔断打开后的冷却时长（毫秒），到期后允许一个半开探测请求。
         */
        private long openCooldownMs = 60000;

        /**
         * 半开探测租约时长（秒）。
         *
         * <p>冷却结束后同一时刻只允许一个请求作为探测；其它请求继续按熔断处理，
         * 避免故障提供方在恢复瞬间被并发请求再次打垮。</p>
         */
        private int halfOpenProbeTtlSeconds = 30;
    }

    /**
     * 备用模型配置（OpenAI 兼容端点）。
     *
     * <p>备用模型只在主模型不可用或熔断打开时按顺序尝试，不参与日常流量分配。未启用
     * 时降级链长度为 1，行为与单模型直连一致，不影响既有部署。密钥只从环境变量注入，
     * 不写入配置文件。</p>
     */
    @Data
    public static class Fallback {

        /**
         * 是否启用备用模型；默认关闭。
         */
        private boolean enabled = false;

        /**
         * 备用跳在审计与指标中的提供方标识。
         *
         * <p>必须与主提供方区分：熔断按提供方维度计数，共用标识会让主备互相影响。
         * 主提供方为 openai 时应改成另一个名字。</p>
         */
        private String providerName = "openai-compatible";

        /**
         * OpenAI 兼容端点的完整地址，需要包含版本段（如 /compatible-mode/v1）。
         */
        private String baseUrl = "";

        /**
         * 备用端点密钥；只从环境变量注入，不写入配置文件。
         */
        private String apiKey = "";

        /**
         * 备用模型名。
         */
        private String model = "";

        /**
         * 备用模型单次调用超时（毫秒）。
         *
         * <p>独立于主模型超时：备用端点通常走公网，给更短的超时可以避免降级请求把
         * 用户等待拖得过长。</p>
         */
        private long timeoutMs = 30000;
    }

    /**
     * 场景级思考（推理）模型配置。
     *
     * <p>只对 {@code ai_scene_config.thinking_enabled=1} 且本开关开启的场景生效：网关会把
     * 思考模型放在降级链首位，失败后仍可回落到主模型与备用模型，绝不因为云端推理不可用
     * 而阻断对话。未开启思考的场景完全不触碰此端点，不产生思考延迟与成本（L2 场景级成本隔离）。</p>
     *
     * <p>模型通过 DashScope OpenAI 兼容协议调用，请求体带 {@code enable_thinking=true}；
     * 思考 token 与正文 token 一起由 Spring AI 的 {@code Usage} 聚合，沿用现有配额、并发与
     * 审计链路，无需单独计费口径。密钥只从环境变量注入，不写入配置文件。</p>
     */
    @Data
    public static class Thinking {

        /** 是否启用场景级思考模型；默认关闭。 */
        private boolean enabled = false;

        /**
         * 思考跳在审计与指标中的提供方标识；必须与主、备提供方区分，避免熔断状态混用。
         */
        private String providerName = "dashscope-thinking";

        /** OpenAI 兼容端点完整地址，需要包含版本段（如 /compatible-mode/v1）。 */
        private String baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1";

        /** 思考端点密钥；只从环境变量注入，不写入配置文件。 */
        private String apiKey = "";

        /** 支持思考模式的推理模型名（DashScope 兼容端点，如 qwen-plus / qwen3 系列）。 */
        private String model = "";

        /** 思考模型单次调用超时（毫秒）；思考推理耗时通常高于普通对话，默认 60 秒。 */
        private long timeoutMs = 60000;
    }
}
