package com.hbue.ordering.common.web.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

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
     * 缺少 binder 的告警只打一次，避免每条事件刷一行。
     */
    private final AtomicBoolean missingBinderWarned = new AtomicBoolean(false);

    /**
     * 创建上报器。
     *
     * @param properties   审计配置
     * @param streamBridge Stream 桥接器（可能不存在）
     * @param objectMapper JSON 序列化器
     */
    public AuditPublisher(
            AuditProperties properties,
            ObjectProvider<StreamBridge> streamBridge,
            ObjectMapper objectMapper
    ) {
        this.properties = properties;
        this.streamBridge = streamBridge;
        this.objectMapper = objectMapper;
    }

    /**
     * 提交一条审计事件。
     *
     * <p>同步发送、不重试：失败即降级为本地审计日志。重试交给 Broker 的消费侧重投，
     * 生产侧重试只会把故障时的响应时间放大到业务线程上。</p>
     *
     * @param event 审计事件
     */
    public void publish(AuditEvent event) {
        if (event == null || !properties.isEnabled()) {
            return;
        }
        StreamBridge bridge = streamBridge.getIfAvailable();
        if (bridge == null) {
            if (missingBinderWarned.compareAndSet(false, true)) {
                TRANSPORT_LOG.warn("未找到 StreamBridge，审计事件不会入库，仅保留本地审计日志");
            }
            return;
        }
        try {
            boolean sent = bridge.send(
                    properties.getBindingName(),
                    MessageBuilder.withPayload(event)
                            .setHeader(KEY_HEADER, event.eventId())
                            .build()
            );
            if (!sent) {
                degrade(event, "broker 未确认接收");
            }
        } catch (RuntimeException ex) {
            degrade(event, ex.getClass().getSimpleName());
        }
    }

    /**
     * 投递失败时的降级：告警走传输通道，完整事件写进审计事实通道。
     *
     * @param event  未送达的事件
     * @param reason 失败原因
     */
    private void degrade(AuditEvent event, String reason) {
        TRANSPORT_LOG.warn("审计事件投递失败 action={} reason={}", event.action(), reason);
        try {
            AUDIT_LOG.error("audit-undelivered {}", objectMapper.writeValueAsString(event));
        } catch (Exception ex) {
            AUDIT_LOG.error("审计事件投递失败且无法序列化 action={} eventId={}",
                    event.action(), event.eventId(), ex);
        }
    }
}
