package com.hbue.ordering.common.web.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 审计事件上报器。
 *
 * <p>把事件投到 Spring Cloud Stream 的 {@code auditEvents-out-0} 输出绑定，由 RocketMQ
 * 负责持久化、重投与削峰；统计服务消费后写入 {@code audit_db}。本类不再自己维护队列、
 * 重试或兜底文件——那些是消息中间件已经做过且做得更好的事。</p>
 *
 * <p>投递失败不抛异常也不阻塞业务：审计的价值在于记录，不在于阻断。失败时把整条事件
 * 以 JSON 写进 {@code AUDIT} 通道，本地审计文件仍留有完整痕迹，可人工回放；
 * 运维告警单独走 {@code AUDIT_TRANSPORT} 通道，不污染审计事实文件。</p>
 *
 * <p>服务若没有配置 Stream binder，{@link ObjectProvider} 取不到 {@link StreamBridge}，
 * 此时只记录一次告警并退化为「仅本地日志」，不影响服务启动。</p>
 *
 * <p>投递结果同时登记为 Micrometer 指标（{@code audit.publish.success} /
 * {@code failure} / {@code rejected} / {@code unavailable}，以及队列深度
 * {@code audit.publish.queue.depth}）。日志只能回答「刚才失败过」，指标才能回答
 * 「失败率是多少、队列是否在堆积」；没有引入 actuator 的服务注册表为空，此处全部退化为空操作。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@Component
public class AuditPublisher {

    /**
     * 审计事实通道：投递失败时用它在本地留全量事件。
     */
    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUDIT");

    /**
     * 传输告警通道：与审计事实分开，方便告警规则只订阅这一个 logger。
     */
    private static final Logger TRANSPORT_LOG = LoggerFactory.getLogger("AUDIT_TRANSPORT");

    /**
     * 消息键头，供 Broker 按事件 ID 分区与排查。
     */
    private static final String KEY_HEADER = "KEYS";

    /**
     * 审计上报配置。
     */
    private final AuditProperties properties;

    /**
     * Stream 桥接器。服务没有 binder 时为空。
     */
    private final ObjectProvider<StreamBridge> streamBridge;

    /**
     * 序列化器，仅用于投递失败时把事件写进本地审计日志。
     */
    private final ObjectMapper objectMapper;

    /**
     * 缺少 binder 时同类告警的间隔（毫秒）。
     *
     * <p>不能只告警一次：进程长期运行后运维可能错过启动期那一条，之后所有审计都只落
     * 本地文件却无人知晓。也不能每条都打：审计事件可能集中爆发，刷屏会淹没其它告警。
     * 折中为每分钟最多一条，既能持续提示，又不会失控。</p>
     */
    private static final long MISSING_BINDER_WARN_INTERVAL_MILLIS = 60_000L;

    /**
     * 上次输出「缺少 binder」告警的时间戳，用于节流。
     */
    private final AtomicLong lastMissingBinderWarnAt = new AtomicLong(0L);

    /**
     * 待投递队列容量。
     *
     * <p>与审计文件的异步 appender 同量级：正常流量下远用不到，突发时用来吸收抖动。</p>
     */
    private static final int QUEUE_CAPACITY = 2048;

    /**
     * 待投递队列。
     *
     * <p>单独持有引用是为了注册队列深度指标：只靠「投递失败」计数无法区分
     * 「Broker 慢」与「Broker 挂了」，而队列深度持续贴近容量说明投递速度已经跟不上产生速度。</p>
     */
    private final BlockingQueue<Runnable> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);

    /**
     * 投递线程池：单线程、有界队列。
     *
     * <p>必须是异步的：Broker 不可用时 {@code StreamBridge.send} 会等到发送超时（3 秒），
     * 如果同步执行，登录、下单这类主流程会平白多等 3 秒。审计是旁路，不能把消息中间件的
     * 故障传导成业务延迟。</p>
     *
     * <p>单线程保证同一服务内的事件按产生顺序投递；有界队列 + 拒绝策略保证内存不会被
     * 无界堆积拖垮。队列满时丢弃的是「入库」路径，本地审计文件仍已写入，不会出现完全无痕。</p>
     */
    private final ExecutorService executor = new ThreadPoolExecutor(
            1,
            1,
            0L,
            TimeUnit.MILLISECONDS,
            queue,
            runnable -> {
                Thread thread = new Thread(runnable, "audit-publisher");
                thread.setDaemon(true);
                return thread;
            },
            this::rejectTask
    );

    /**
     * 队列满或容器关闭时的拒绝策略。
     *
     * <p>写成方法而不是内联 lambda：拒绝策略在字段初始化时创建，而计数器在构造器里才赋值，
     * 内联引用会构成非法的字段前向引用；走方法体则只在真正拒绝时才读取字段。</p>
     *
     * @param runnable 未能入队的任务
     * @param pool     线程池
     */
    private void rejectTask(Runnable runnable, ThreadPoolExecutor pool) {
        increment(rejectedCounter);
        TRANSPORT_LOG.warn(
                "审计投递队列已满或投递线程已停止，事件不会入库，仅保留本地审计日志；请检查 Broker 可用性");
    }

    /**
     * 成功投递计数。Broker 确认接收后自增。
     */
    private Counter successCounter;

    /**
     * 投递失败计数。Broker 明确返回未接收、或发送抛异常时自增。
     */
    private Counter failureCounter;

    /**
     * 入队被拒绝计数。队列满或容器关闭中时自增，这部分事件只存在于本地审计文件。
     */
    private Counter rejectedCounter;

    /**
     * 缺少 binder 计数。服务没有配置消息中间件时自增。
     */
    private Counter unavailableCounter;

    /**
     * 创建上报器。
     *
     * @param properties           审计配置
     * @param streamBridge         Stream 桥接器（可能不存在）
     * @param meterRegistry        Micrometer 注册表（可能不存在）
     * @param objectMapper         JSON 序列化器
     */
    public AuditPublisher(
            AuditProperties properties,
            ObjectProvider<StreamBridge> streamBridge,
            ObjectProvider<MeterRegistry> meterRegistry,
            ObjectMapper objectMapper
    ) {
        this.properties = properties;
        this.streamBridge = streamBridge;
        this.objectMapper = objectMapper;
        MeterRegistry registry = meterRegistry.getIfAvailable();
        this.successCounter = registerCounter(registry, "success", "已投递到消息中间件的审计事件数");
        this.failureCounter = registerCounter(registry, "failure", "投递失败、降级为本地审计日志的事件数");
        this.rejectedCounter = registerCounter(registry, "rejected", "入队被拒绝、仅存于本地审计文件的事件数");
        this.unavailableCounter = registerCounter(registry, "unavailable", "因未配置消息中间件而未入库的事件数");
        if (registry != null) {
            // 队列深度持续贴近容量说明投递速度跟不上产生速度，比单看失败数更早暴露 Broker 劣化。
            Gauge.builder("audit.publish.queue.depth", queue, Collection::size)
                    .description("审计投递队列中待发送的事件数，容量 " + QUEUE_CAPACITY)
                    .register(registry);
        }
    }

    /**
     * 注册一个投递结果计数器。
     *
     * <p>注册表为空时返回 {@code null}，调用点统一走 {@link #increment(Counter)} 判空，
     * 这样未引入 actuator 的服务不需要任何额外配置，只是没有指标而已。</p>
     *
     * @param registry    注册表，可为空
     * @param result      结果标识，作为指标名后缀
     * @param description 指标说明
     * @return 计数器；注册表为空时为 {@code null}
     */
    private static Counter registerCounter(MeterRegistry registry, String result, String description) {
        if (registry == null) {
            return null;
        }
        return Counter.builder("audit.publish." + result)
                .description(description)
                .register(registry);
    }

    /**
     * 计数器自增，计数器缺失时什么也不做。
     *
     * @param counter 计数器，可为空
     */
    private static void increment(Counter counter) {
        if (counter != null) {
            counter.increment();
        }
    }

    /**
     * 提交一条审计事件。
     *
     * <p>只入队不发送，调用线程立即返回。Broker 不可用时发送会等到 3 秒超时，若在业务
     * 线程上同步执行，登录、下单等主流程会被消息中间件故障拖慢；审计是旁路，不能把
     * 基础设施故障传导成业务延迟。</p>
     *
     * @param event 审计事件
     */
    public void publish(AuditEvent event) {
        if (event == null || !properties.isEnabled()) {
            return;
        }
        try {
            // 只做入队，真正的发送在单线程里完成；调用方（业务线程）立即返回。
            executor.execute(() -> doPublish(event));
        } catch (RejectedExecutionException ex) {
            // 正常路径不会到这里：拒绝策略在 rejectTask 里已经计数并告警，且它不抛异常。
            // 保留捕获是为了兜住「拒绝策略本身失效」这种异常情况，避免把异常抛给业务线程。
            // 这里不再重复计数，否则同一次丢弃会被算两次。
            TRANSPORT_LOG.warn("审计事件未能进入投递队列 eventId={} action={}",
                    event.eventId(), event.action());
        }
    }

    /**
     * 真正执行发送。
     *
     * <p>同步发送、不重试：失败即降级为本地审计日志。重试交给 Broker 的消费侧重投，
     * 生产侧重试只会把故障时的耗时放大到投递线程上。</p>
     *
     * @param event 审计事件
     */
    private void doPublish(AuditEvent event) {
        StreamBridge bridge = streamBridge.getIfAvailable();
        if (bridge == null) {
            increment(unavailableCounter);
            warnMissingBinder();
            return;
        }
        try {
            boolean sent = bridge.send(
                    properties.getBindingName(),
                    MessageBuilder.withPayload(event)
                            .setHeader(KEY_HEADER, event.eventId())
                            .build()
            );
            if (sent) {
                increment(successCounter);
            } else {
                degrade(event, "broker 未确认接收");
            }
        } catch (RuntimeException ex) {
            degrade(event, ex.getClass().getSimpleName());
        }
    }

    /**
     * 容器关闭时停止投递线程。
     *
     * <p>先停止接收新任务，再给队列最多 3 秒排空时间；超时则中断。审计事件在入队前
     * 已经写入本地审计文件，即使这里丢掉了少量未发送事件，也不会完全无痕。</p>
     */
    @PreDestroy
    void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(3, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 输出「缺少 StreamBridge」告警，按分钟节流。
     *
     * <p>用 CAS 抢占本分钟的输出权：多线程同时发现缺失时只有一个线程真正打日志，
     * 其余线程直接返回，避免并发场景下同一秒刷出多条相同告警。</p>
     */
    private void warnMissingBinder() {
        long now = System.currentTimeMillis();
        long last = lastMissingBinderWarnAt.get();
        if (now - last < MISSING_BINDER_WARN_INTERVAL_MILLIS) {
            return;
        }
        if (lastMissingBinderWarnAt.compareAndSet(last, now)) {
            TRANSPORT_LOG.warn(
                    "未找到 StreamBridge，审计事件不会入库，仅保留本地审计日志；同类告警每分钟最多一条"
            );
        }
    }

    /**
     * 投递失败时的降级：告警走传输通道，完整事件写进审计事实通道。
     *
     * @param event  未送达的事件
     * @param reason 失败原因
     */
    private void degrade(AuditEvent event, String reason) {
        increment(failureCounter);
        // 带上事件标识与动作：只有「投递失败」四个字无法定位是哪条审计丢了，
        // 也无法与本地 audit-undelivered 行对应，排障时等于没有信息。
        TRANSPORT_LOG.warn(
                "审计事件投递失败 eventId={} service={} action={} targetType={} reason={}",
                event.eventId(),
                event.serviceName(),
                event.action(),
                event.targetType(),
                reason
        );
        try {
            AUDIT_LOG.error("audit-undelivered {}", objectMapper.writeValueAsString(event));
        } catch (Exception ex) {
            AUDIT_LOG.error("审计事件投递失败且无法序列化 action={} eventId={}",
                    event.action(), event.eventId(), ex);
        }
    }
}
