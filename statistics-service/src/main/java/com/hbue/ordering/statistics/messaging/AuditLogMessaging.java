package com.hbue.ordering.statistics.messaging;

import com.hbue.ordering.common.web.audit.AuditEvent;
import com.hbue.ordering.statistics.service.AuditLogService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.support.ErrorMessage;

import java.util.function.Consumer;

/**
 * 审计事件的 RocketMQ 消费配置。
 *
 * <p>各业务服务把管理动作投到 {@code audit-events-v1}，这里统一落库。写入失败时异常
 * 交回 Binder，由 RocketMQ 延迟重投；重复消息靠 {@code event_id} 唯一索引幂等跳过，
 * 因此重投不会产生重复行。</p>
 *
 * <p>消费组从最早位点开始：审计不能在「消费者没起来的这段时间」里丢掉事件。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "statistics.audit-messaging.enabled", havingValue = "true", matchIfMissing = true)
public class AuditLogMessaging {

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
     * @return 消费函数
     */
    @Bean
    public Consumer<AuditEvent> auditLogIngest() {
        return auditLogService::record;
    }

    /**
     * 显式重抛消费错误，避免默认错误通道只记日志就确认消息。
     *
     * @return 错误处理函数
     */
    @Bean
    public Consumer<ErrorMessage> auditLogRetryError() {
        return error -> {
            throw new IllegalStateException("审计事件入库失败，交由 RocketMQ 重试", error.getPayload());
        };
    }
}
