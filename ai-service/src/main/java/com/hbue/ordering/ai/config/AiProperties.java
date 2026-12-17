package com.hbue.ordering.ai.config;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.ZoneId;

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
        try {
            // ZoneId.of 在时区名称非法时抛出异常，这里统一包装成可读的启动错误。
            ZoneId.of(quota.getZone());
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("ai.quota.zone 不是合法时区：" + quota.getZone(), exception);
        }
        validateVector();
        validateMemory();
        validateMessageOutbox();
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
     * token 配额参数。
     *
     * <p>token 用量按模型返回的 Usage 记账：调用前只做余额预检，调用后按实际输出与
     * 输入 token 合计回写。预检与扣减之间不是严格原子预留，极端并发下可能有一小段
     * 越界；这是为了不因预估 token 而误伤正常请求，后续引入并发信号量再收紧。</p>
     */
    @Data
    public static class Quota {

        /**
         * 单个用户每个自然日允许消耗的 token 总数。
         */
        private long userDailyTokens = 20_000L;

        /**
         * 全平台每个自然日允许消耗的 token 总数，用于兜底成本上限。
         */
        private long globalDailyTokens = 5_000_000L;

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
}
