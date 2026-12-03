package com.hbue.ordering.audit.messaging;

import com.hbue.ordering.audit.service.AuditLogService;
import com.hbue.ordering.common.web.audit.AuditEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.ErrorMessage;

import java.util.function.Consumer;

/**
 * 审计事件的 RocketMQ 消费配置。
 *
 * <p>各业务服务把管理动作投到 {@code audit-events-v1}，这里作为<b>唯一</b>消费者落库。
 * 写入失败时异常交回 Binder，由 RocketMQ 延迟重投；重复消息靠 {@code event_id}
 * 唯一索引幂等跳过，因此重投不会产生重复行。</p>
 *
 * <p>消费组从最早位点开始（配置在 {@code application.yml}）：审计不能在「消费者没起来
 * 的这段时间」里丢掉事件。历史消息会被重放一次，全部命中唯一索引被跳过，无害。</p>
 *
 * <p><b>不要与 {@code statistics-service} 原来的消费组并行运行</b>：两个消费组会各自
 * 收到一份完整消息，唯一索引虽然挡住重复行，但两边都在写、都在重试，白烧连接与重投配额。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@Configuration(proxyBeanMethods = false)
public class AuditLogMessaging {

    /**
     * 本类日志对象。
     *
     * <p>消费失败必须在这里留一条 ERROR：错误处理器把异常抛回 Binder 后，重试过程由
     * 中间件接管，应用侧不再有其它可见痕迹；没有这行日志，重试耗尽进死信时线上完全无感。</p>
     */
    private static final Logger LOG = LoggerFactory.getLogger(AuditLogMessaging.class);

    /**
     * 审计流水服务。
     */
    private final AuditLogService auditLogService;

    /**
     * 创建消费配置。
     *
     * @param auditLogService 审计流水服务
     */
    public AuditLogMessaging(AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
    }

    /**
     * 消费一条审计事件并写库；异常向外传播以触发 Broker 重投。
     *
     * <p>Bean 名必须与 {@code spring.cloud.function.definition} 中的函数名一致，
     * 否则 Spring Cloud Stream 找不到绑定点，服务启动即失败。</p>
     *
     * @return 消费函数
     */
    @Bean
    public Consumer<AuditEvent> auditLogIngest() {
        return auditLogService::record;
    }

    /**
     * 显式重抛消费错误，避免默认错误通道只记日志就确认消息。
     *
     * <p>少了这个处理器，写库失败会被当成「已消费」，事件静默丢失——对审计来说
     * 这是最不可接受的失败方式。</p>
     *
     * @return 错误处理函数
     */
    @Bean
    public Consumer<ErrorMessage> auditLogRetryError() {
        return error -> {
            // ErrorMessage 的载荷是异常本身，原始事件要从 getOriginalMessage() 里取。
            Throwable cause = error.getPayload();
            AuditEvent event = originalEvent(error);
            if (event != null) {
                LOG.error("审计事件入库失败，交由 RocketMQ 重试 eventId={} action={} service={} targetType={}",
                        event.eventId(), event.action(), event.serviceName(), event.targetType(), cause);
            } else {
                // 取不到原始事件说明失败发生在反序列化阶段，只能记录异常本身。
                LOG.error("审计事件入库失败且无法解析原始事件，交由 RocketMQ 重试", cause);
            }
            throw new IllegalStateException("审计事件入库失败，交由 RocketMQ 重试", cause);
        };
    }

    /**
     * 从错误消息中还原原始审计事件。
     *
     * <p>反序列化失败时原始载荷不是 {@link AuditEvent}，此处返回 null，由调用方退化为
     * 只记录异常，避免因强制类型转换再抛一个无关异常。</p>
     *
     * @param error 错误消息
     * @return 原始审计事件；无法还原时为 null
     */
    private static AuditEvent originalEvent(ErrorMessage error) {
        Message<?> original = error.getOriginalMessage();
        if (original != null && original.getPayload() instanceof AuditEvent event) {
            return event;
        }
        return null;
    }
}
