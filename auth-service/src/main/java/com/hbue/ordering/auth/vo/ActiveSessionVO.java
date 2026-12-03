package com.hbue.ordering.auth.vo;

import java.time.Instant;

/**
 * 管理端可见的活动会话。
 *
 * <p>刻意不返回 Refresh Token 本身——那是可直接换发访问令牌的凭据，一旦出现在
 * 管理端响应里，会话列表页就成了凭据分发接口。用随机 sessionId 作为操作句柄，
 * 服务端再反查令牌。</p>
 *
 * @param sessionId    会话标识，供单设备下线使用
 * @param deviceLabel  设备标签，由 User-Agent 推导
 * @param clientIp     登录来源 IP
 * @param issuedAt     会话链首次签发时间
 * @param lastActiveAt 当前这枚令牌的签发时间，近似表示最近活动时间
 * @param expiresAt    当前令牌过期时间
 *
 * @author order-system
 * @date 2026-12-03
 */
public record ActiveSessionVO(
        String sessionId,
        String deviceLabel,
        String clientIp,
        Instant issuedAt,
        Instant lastActiveAt,
        Instant expiresAt
) {
}
