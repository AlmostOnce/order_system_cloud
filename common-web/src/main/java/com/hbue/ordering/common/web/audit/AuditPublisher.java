package com.hbue.ordering.common.web.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 审计事件上报器。
 *
 * <p>把审计事件从业务线程剥离：{@code publish} 只做一次非阻塞入队，
 * 由单条守护线程按序投递到统计服务的内部接收接口。投递失败先本地重试，
 * 仍然失败则追加到兜底文件，按分钟回放，保证「业务成功但审计丢失」不会静默发生。</p>
 *
 * <p>为什么用 HTTP 而不是 MQ：全平台 14 个服务里有 4 个（auth、file、payment、support）
 * 没有 RocketMQ 依赖，走消息会逼出「MQ + HTTP 兜底」两套实现；审计事件量小、
 * 允许秒级延迟，单条 HTTP 路径即可覆盖全部服务，生产者接口也不必随基础设施分叉。</p>
 *
 * <p>为什么不让上报失败影响业务：审计的价值在于记录，不在于阻断。队列满或接收端不可用时
 * 一律降级到兜底文件并告警，业务方法照常返回。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@Component
public class AuditPublisher {

    /**
     * 审计通道日志。兜底与回放的异常走这里，不污染业务日志。
     */
    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUDIT");

    /**
     * 单次投递的最大尝试次数（含首次）。
     */
    private static final int MAX_ATTEMPTS = 3;

    /**
     * 兜底文件读写锁：回放线程与投递线程可能同时写同一个文件。
     */
    private final Object fallbackLock = new Object();

    /**
     * 配置项。
     */
    private final AuditProperties properties;

    /**
     * 与接收端一致的 JSON 序列化器。
     */
    private final ObjectMapper objectMapper;

    /**
     * 服务名，随事件一起入库，便于定位是哪个服务产生的动作。
     */
    private final String serviceName;

    /**
     * 服务间内部调用共享密钥，与 internal.scope.token 同一把。
     */
    private final String internalToken;

    /**
     * 待投递队列。延迟到 {@link #init()} 创建，因为配置项在构造完成后才绑定。
     */
    private BlockingQueue<AuditEvent> queue;

    /**
     * 复用的 HTTP 客户端；超时在建连时统一约束。
     */
    private HttpClient httpClient;

    /**
     * 兜底文件路径。
     */
    private Path fallbackPath;

    /**
     * 后台投递线程。
     */
    private Thread worker;

    /**
     * 控制后台线程退出；置 false 后线程会先排空队列再结束。
     */
    private volatile boolean running = true;

    /**
     * 创建上报器。仅保存依赖，连接与队列在 {@link #init()} 中建立。
     *
     * @param properties   审计配置
     * @param objectMapper JSON 序列化器
     * @param serviceName  当前服务名
     * @param internalToken 服务间内部调用共享密钥
     */
    public AuditPublisher(
            AuditProperties properties,
            ObjectMapper objectMapper,
            @Value("${spring.application.name:unknown}") String serviceName,
            @Value("${internal.scope.token:}") String internalToken
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.serviceName = serviceName;
        this.internalToken = internalToken;
    }

    /**
     * 建立队列、HTTP 客户端与后台投递线程。
     */
    @PostConstruct
    public void init() {
        this.queue = new ArrayBlockingQueue<>(Math.max(16, properties.getQueueCapacity()));
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(properties.getTimeoutSeconds()))
                .build();
        this.fallbackPath = Paths.get(properties.getFallbackFile());
        if (!properties.isEnabled()) {
            return;
        }
        this.worker = new Thread(this::drainLoop, "audit-publisher-" + serviceName);
        this.worker.setDaemon(true);
        this.worker.start();
    }

    /**
     * 停止投递线程，并把队列中尚未发出的事件落兜底文件，避免停机丢审计。
     */
    @PreDestroy
    public void shutdown() {
        running = false;
        if (worker != null) {
            worker.interrupt();
            try {
                worker.join(Duration.ofSeconds(3).toMillis());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            worker = null;
        }
        if (queue == null) {
            return;
        }
        List<AuditEvent> remaining = new ArrayList<>();
        queue.drainTo(remaining);
        remaining.forEach(this::appendFallback);
    }

    /**
     * 提交一条审计事件。
     *
     * <p>方法不抛异常、不阻塞：队列满时直接落兜底文件。调用方（通常是
     * {@link ManagementAuditLogger}）可以把它放在业务方法的任意位置而不改变事务语义。</p>
     *
     * @param event 审计事件
     */
    public void publish(AuditEvent event) {
        if (event == null || !properties.isEnabled() || queue == null) {
            return;
        }
        // 非阻塞入队：容量上限是明确的背压信号，落盘比阻塞业务线程更合适。
        if (!queue.offer(event)) {
            AUDIT_LOG.warn("审计队列已满，转落兜底文件 service={} action={}",
                    event.serviceName(), event.action());
            appendFallback(event);
        }
    }

    /**
     * 后台投递循环。保持单线程，让同一服务的事件按发生顺序入库。
     *
     * <p>兜底回放也挂在这条线程上按间隔触发，而不是用 {@code @Scheduled}：
     * 全平台并非每个服务都开启了调度，注解在未开启的服务里会静默不生效，
     * 那样兜底文件就永远补不出去。</p>
     */
    private void drainLoop() {
        long replayInterval = Math.max(10_000L, properties.getReplayDelayMs());
        long nextReplayAt = System.currentTimeMillis() + replayInterval;
        while (running || (queue != null && !queue.isEmpty())) {
            try {
                AuditEvent event = queue.poll(500, TimeUnit.MILLISECONDS);
                if (event != null && !deliver(event)) {
                    appendFallback(event);
                }
                if (System.currentTimeMillis() >= nextReplayAt) {
                    replayFallback();
                    nextReplayAt = System.currentTimeMillis() + replayInterval;
                }
            } catch (InterruptedException ex) {
                // shutdown 主动打断：恢复中断位后退出，剩余事件由 shutdown 统一清理。
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * 回放兜底文件，把此前没送出去的事件补投。
     *
     * <p>未启用上报或没有兜底文件时直接返回。逐行投递，成功的行不再写回；
     * 只有全部成功才删除文件，避免半途失败把未投递事件抹掉。</p>
     */
    public void replayFallback() {
        if (!properties.isEnabled() || fallbackPath == null || !Files.exists(fallbackPath)) {
            return;
        }
        List<String> lines;
        synchronized (fallbackLock) {
            try {
                lines = Files.readAllLines(fallbackPath, StandardCharsets.UTF_8);
            } catch (IOException ex) {
                AUDIT_LOG.warn("审计兜底文件读取失败 path={}", fallbackPath, ex);
                return;
            }
        }
        if (lines.isEmpty()) {
            return;
        }
        List<String> failed = new ArrayList<>();
        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            AuditEvent event = parse(line);
            // 解析不出来的行是无主脏数据，直接丢弃，否则会永远卡在文件里反复重试。
            if (event != null && !deliver(event)) {
                failed.add(line);
            }
        }
        synchronized (fallbackLock) {
            try {
                if (failed.isEmpty()) {
                    Files.deleteIfExists(fallbackPath);
                } else {
                    Files.write(fallbackPath, failed, StandardCharsets.UTF_8,
                            StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
                }
            } catch (IOException ex) {
                AUDIT_LOG.warn("审计兜底文件回写失败 path={}", fallbackPath, ex);
            }
        }
        if (!failed.isEmpty()) {
            AUDIT_LOG.warn("审计兜底回放仍有 {} 条未送达 path={}", failed.size(), fallbackPath);
        }
    }

    /**
     * 投递单条事件，失败按退避重试。
     *
     * @param event 审计事件
     * @return 接收端返回 2xx 时为 true
     */
    private boolean deliver(AuditEvent event) {
        String body;
        try {
            body = objectMapper.writeValueAsString(event);
        } catch (Exception ex) {
            AUDIT_LOG.warn("审计事件序列化失败 action={}", event.action(), ex);
            return false;
        }
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(properties.getCollectorUrl()))
                    .timeout(Duration.ofSeconds(properties.getTimeoutSeconds()))
                    .header("Content-Type", "application/json")
                    .header("X-Internal-Token", internalToken == null ? "" : internalToken)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
        } catch (IllegalArgumentException ex) {
            AUDIT_LOG.warn("审计接收地址非法 url={}", properties.getCollectorUrl(), ex);
            return false;
        }
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                HttpResponse<String> response =
                        httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (response.statusCode() >= 200 && response.statusCode() < 300) {
                    return true;
                }
                // 4xx 是本服务与接收端的契约问题，重试不会变好，直接转兜底等人工介入。
                if (response.statusCode() >= 400 && response.statusCode() < 500) {
                    AUDIT_LOG.warn("审计上报被拒绝 status={} action={}",
                            response.statusCode(), event.action());
                    return false;
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            } catch (IOException ex) {
                if (attempt == MAX_ATTEMPTS) {
                    AUDIT_LOG.warn("审计上报失败 action={}", event.action(), ex);
                }
            }
            sleepBeforeRetry(attempt);
        }
        return false;
    }

    /**
     * 递增退避，避免接收端抖动时被瞬时打满。
     *
     * @param attempt 第几次尝试
     */
    private void sleepBeforeRetry(int attempt) {
        try {
            Thread.sleep(200L * attempt);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 把事件追加到兜底文件，并控制文件行数上限。
     *
     * @param event 未能投递的事件
     */
    private void appendFallback(AuditEvent event) {
        String line;
        try {
            line = objectMapper.writeValueAsString(event);
        } catch (Exception ex) {
            AUDIT_LOG.warn("审计兜底序列化失败 action={}", event.action(), ex);
            return;
        }
        synchronized (fallbackLock) {
            try {
                Path parent = fallbackPath.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                List<String> lines = Files.exists(fallbackPath)
                        ? new ArrayList<>(Files.readAllLines(fallbackPath, StandardCharsets.UTF_8))
                        : new ArrayList<>();
                lines.add(line);
                // 超限丢最旧：兜底文件是应急通道，不能让磁盘变成无界队列。
                while (lines.size() > Math.max(1, properties.getFallbackMaxLines())) {
                    lines.remove(0);
                }
                Files.write(fallbackPath, lines, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            } catch (IOException ex) {
                // 连兜底都写不了时只剩日志通道，这是最后一道痕迹。
                AUDIT_LOG.error("审计兜底文件写入失败，事件仅保留在日志中 line={}", line, ex);
            }
        }
    }

    /**
     * 解析兜底文件中的一行。
     *
     * @param line JSON 行
     * @return 解析成功的事件；无法解析时为 null
     */
    private AuditEvent parse(String line) {
        try {
            return objectMapper.readValue(line, AuditEvent.class);
        } catch (Exception ex) {
            return null;
        }
    }
}
