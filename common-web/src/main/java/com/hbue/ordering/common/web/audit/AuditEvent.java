package com.hbue.ordering.common.web.audit;

import java.time.Instant;

/**
 * 一次管理操作审计事件。
 *
 * <p>字段与审计表 {@code audit_db.management_audit_log} 一一对应。事件在各业务服务内
 * 生成，由 {@link AuditPublisher} 异步入库；本对象只承载「发生了什么」，不含任何
 * 写库或重试逻辑。</p>
 *
 * <p>安全约束：操作者身份一律取服务端解析出的认证上下文，绝不采用请求体里的
 * {@code operatorId}，否则审计可被伪造。</p>
 *
 * @param eventId     事件唯一标识，形如 {@code 服务名:UUID}，同时作为入库幂等键
 * @param requestId   同一请求的串联标识，取自 MDC；网关未透传时为空
 * @param occurredAt  动作发生时间，以服务端时钟为准
 * @param serviceName 产生事件的服务名
 * @param actorUserId 操作者用户主键；匿名场景为空
 * @param actorRole   操作者角色编码快照，未解析为 ANONYMOUS
 * @param action      动作码，如 {@code ORDER_STATUS_ADVANCE}
 * @param targetType  目标类型，如 {@code ORDER}
 * @param targetId    目标标识
 * @param outcome     {@code SUCCESS} 或 {@code FAILURE}
 * @param errorCode   失败时的业务错误码
 * @param before      变更前关键字段白名单快照
 * @param after       变更后关键字段白名单快照
 * @param clientIp    来源 IP
 * @param userAgent   客户端标识，已截断
 * @author order-system
 * @date 2026-11-30
 */
public record AuditEvent(
        String eventId,
        String requestId,
        Instant occurredAt,
        String serviceName,
        Long actorUserId,
        String actorRole,
        String action,
        String targetType,
        String targetId,
        String outcome,
        String errorCode,
        Object before,
        Object after,
        String clientIp,
        String userAgent
) {

    /**
     * 成功与失败的固定取值；入库前统一大写，避免同一语义出现多种写法。
     */
    public static final String SUCCESS = "SUCCESS";

    /**
     * 失败结果的固定取值。
     */
    public static final String FAILURE = "FAILURE";

    /**
     * 角色无法解析时的占位值。
     */
    public static final String ANONYMOUS = "ANONYMOUS";

    /**
     * 客户端标识的最大存储长度，与表字段一致。
     */
    public static final int USER_AGENT_MAX_LENGTH = 256;
}
