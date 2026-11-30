package com.hbue.ordering.statistics.vo;

import java.time.LocalDateTime;

/**
 * 审计流水展示对象。
 *
 * <p>{@code beforeState} 与 {@code afterState} 以 JSON 原文返回，由前端按需展开；
 * 服务端不再二次解析，避免不同动作的字段结构差异把契约拖成多套 DTO。</p>
 *
 * @param auditId     审计流水主键
 * @param eventId     事件唯一标识
 * @param requestId   请求串联标识
 * @param occurredAt  动作发生时间
 * @param serviceName 产生事件的服务
 * @param actorUserId 操作者用户 ID
 * @param actorRole   操作者角色编码快照
 * @param action      动作码
 * @param targetType  目标类型
 * @param targetId    目标标识
 * @param outcome     SUCCESS / FAILURE
 * @param errorCode   失败时的业务错误码
 * @param beforeState 变更前快照 JSON
 * @param afterState  变更后快照 JSON
 * @param clientIp    来源 IP
 * @param userAgent   客户端标识
 * @author order-system
 * @date 2026-11-30
 */
public record AuditLogVO(
        Long auditId,
        String eventId,
        String requestId,
        LocalDateTime occurredAt,
        String serviceName,
        Long actorUserId,
        String actorRole,
        String action,
        String targetType,
        String targetId,
        String outcome,
        String errorCode,
        String beforeState,
        String afterState,
        String clientIp,
        String userAgent
) {
}
