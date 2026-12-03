package com.hbue.ordering.user.vo;

import java.time.Instant;

/**
 * 管理端展示的活动会话。
 *
 * <p>字段与 auth-service 的 {@code ActiveSessionVO} 按名对应，由 Feign 的 Jackson
 * 解码直接映射；不复用对方的类，避免 user-service 依赖 auth-service 的实现包。</p>
 *
 * @param sessionId    会话标识，供单设备下线使用
 * @param deviceLabel  设备标签
 * @param clientIp     来源 IP
 * @param issuedAt     会话链首次签发时间
 * @param lastActiveAt 最近活动时间
 * @param expiresAt    当前令牌过期时间
 *
 * @author order-system
 * @date 2026-12-03
 */
public record UserSessionVO(
        String sessionId,
        String deviceLabel,
        String clientIp,
        Instant issuedAt,
        Instant lastActiveAt,
        Instant expiresAt
) {
}
