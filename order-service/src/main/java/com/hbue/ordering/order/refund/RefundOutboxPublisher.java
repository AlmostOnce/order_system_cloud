package com.hbue.ordering.order.refund;

import com.hbue.ordering.order.mapper.RefundOutboxMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.scheduling.annotation.Scheduled;
import tools.jackson.databind.ObjectMapper;

/**
 * 订单服务退款 outbox 发布器。
 *
 * <p>与销量 outbox 发布器同构：按数据库退避计划扫描待发事件，先原子占租约再同步发送，
 * Broker 确认后才标记已发布；未确认或异常保留记录并退避重试。多实例部署时同一行只有
 * 抢到租约的实例发送，消费端仍需按 {@code eventId}/{@code refundId} 幂等。</p>
 *
 * @author order-system
 * @date 2026-12-29
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "refund.messaging.enabled", havingValue = "true")
public class RefundOutboxPublisher {

    /**
     * 当前类日志对象。
     */
    private static final Logger log = LoggerFactory.getLogger(RefundOutboxPublisher.class);

    /**
     * 单条事件发送租约（秒），必须大于一次同步发送的最长耗时，避免租约到期后重复外发。
     */
    private static final int LEASE_SECONDS = 30;

    /**
     * 退款事件 outbox 数据访问对象。
     */
    private final RefundOutboxMapper outbox;

    /**
     * JSON 序列化器。
     */
    private final ObjectMapper json;

    /**
     * RocketMQ 同步发送桥。
     */
    private final StreamBridge stream;

    /**
     * 注入 outbox、JSON 序列化器与发送桥。
     *
     * @param outbox 退款事件 outbox 数据访问对象
     * @param json   JSON 序列化器
     * @param stream RocketMQ 同步发送桥
     */
    public RefundOutboxPublisher(RefundOutboxMapper outbox, ObjectMapper json, StreamBridge stream) {
        this.outbox = outbox;
        this.json = json;
        this.stream = stream;
    }

    /**
     * 扫描有界待发送事件；Broker 未确认时保留 outbox 行并让数据库计算下一次重试时间。
     */
    @Scheduled(fixedDelayString = "${refund.messaging.publish-delay-ms:1000}")
    public void publishPending() {
        try {
            for (RefundOutboxRow row : outbox.pending()) {
                try {
                    // 先原子占租约：并发实例同一轮读到同一行时只有一方能推进 next_attempt_at。
                    if (outbox.lease(row.getEventId(), LEASE_SECONDS) != 1) continue;
                    OrderRefundedEvent event = json.readValue(row.getPayload(), OrderRefundedEvent.class);
                    if (!event.valid() || !event.eventId().equals(row.getEventId())
                            || !event.refundId().equals(row.getRefundId())) {
                        throw new IllegalArgumentException("本地退款事件不完整");
                    }
                    boolean confirmed = stream.send("refunded-out-0", MessageBuilder.withPayload(event)
                            .setHeader("KEYS", event.eventId()).build());
                    if (!confirmed) throw new IllegalStateException("Broker 未确认接收退款事件");
                    if (outbox.markPublished(row.getEventId()) != 1) {
                        throw new IllegalStateException("退款事件 outbox 状态未能更新");
                    }
                } catch (Exception exception) {
                    // 退避写入本身失败时只记录，不中断本轮扫描，剩余待发记录仍应继续处理。
                    try {
                        outbox.retryLater(row.getEventId(), exception.getClass().getSimpleName());
                    } catch (RuntimeException retryFailure) {
                        log.error("退款事件退避记录失败，eventId={}", row.getEventId(), retryFailure);
                    }
                    log.warn("退款事件发布待重试，eventId={}", row.getEventId(), exception);
                }
            }
        } catch (Exception exception) {
            log.error("扫描退款事件 outbox 失败", exception);
        }
    }
}
