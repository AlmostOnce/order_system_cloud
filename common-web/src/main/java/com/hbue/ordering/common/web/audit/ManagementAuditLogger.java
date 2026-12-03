package com.hbue.ordering.common.web.audit;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Instant;
import java.util.UUID;

/**
 * 管理操作审计记录器。
 *
 * <p>一次调用产生两路痕迹，互为备份：</p>
 * <ol>
 *   <li>结构化日志写入 {@code AUDIT} 通道，由 logback 分流到 {@code logs/audit/<服务名>-audit.log}；</li>
 *   <li>同一条事件交给 {@link AuditPublisher} 投到 RocketMQ，由统计服务消费后写入
 *       {@code audit_db}，供管理端「系统日志」页查询。</li>
 * </ol>
 *
 * <p>管理端的写操作优先用 {@link Audited} 注解自动采集，只有注解表达不了的场景
 * （如失败后补记、跨方法的状态迁移）才直接调用本类。</p>
 *
 * <p>日志只允许追加：本类不提供任何修改或删除历史记录的入口。</p>
 *
 * @author order-system
 * @date 2026-10-13
 */
@Component
public class ManagementAuditLogger {

    /**
     * 审计专用日志通道，便于日志采集按通道过滤。
     */
    private static final Logger AUDIT_LOG =
            LoggerFactory.getLogger("AUDIT");

    /**
     * Spring Security 角色权限前缀。
     */
    private static final String ROLE_PREFIX = "ROLE_";

    /**
     * 网关与上游透传的请求串联标识键。
     */
    private static final String REQUEST_ID_KEY = "requestId";

    /**
     * 代理链中记录真实来源 IP 的请求头。
     */
    private static final String FORWARDED_FOR_HEADER = "X-Forwarded-For";

    /**
     * 审计事件上报器。
     */
    private final AuditPublisher publisher;

    /**
     * 快照脱敏器。
     *
     * <p>本地审计行与入库事件共用同一份脱敏结果：如果只在入库前脱敏，本地文件仍会留下
     * 明文密码；只在本地下手，数据库又会成为绕过口。两条路径必须同一口径。</p>
     */
    private final AuditMasker masker;

    /**
     * 当前服务名，用于在审计行里区分动作来源。
     */
    private final String serviceName;

    /**
     * 创建审计记录器。
     *
     * @param publisher   审计事件上报器
     * @param masker      快照脱敏器
     * @param serviceName 当前服务名
     */
    public ManagementAuditLogger(
            AuditPublisher publisher,
            AuditMasker masker,
            @Value("${spring.application.name:unknown}") String serviceName
    ) {
        this.publisher = publisher;
        this.masker = masker;
        this.serviceName = serviceName;
    }

    /**
     * 记录一次管理操作。
     *
     * @param actorUserId 操作者用户 ID
     * @param action      操作动作，例如 ORDER_STATUS_ADVANCE
     * @param targetType  目标类型，例如 ORDER
     * @param targetId    目标 ID
     * @param before      变更前状态
     * @param after       变更后状态
     * @param success     操作是否成功
     */
    public void record(
            Long actorUserId,
            String action,
            String targetType,
            Object targetId,
            Object before,
            Object after,
            boolean success
    ) {
        record(actorUserId, action, targetType, targetId, before, after, success, null);
    }

    /**
     * 记录一次管理操作，并补充失败时的业务错误码。
     *
     * <p>失败也要记：越权尝试、参数校验不过、状态机拒绝推进，这些恰恰是排查内部风险时
     * 最需要的那部分痕迹。</p>
     *
     * @param actorUserId 操作者用户 ID
     * @param action      操作动作
     * @param targetType  目标类型
     * @param targetId    目标 ID
     * @param before      变更前状态
     * @param after       变更后状态
     * @param success     操作是否成功
     * @param errorCode   失败时的业务错误码
     */
    public void record(
            Long actorUserId,
            String action,
            String targetType,
            Object targetId,
            Object before,
            Object after,
            boolean success,
            String errorCode
    ) {
        String roleCode = currentRoleCode();
        String requestId = MDC.get(REQUEST_ID_KEY);

        // 先脱敏再使用：后续本地日志与消息事件都只接触脱敏后的值。
        Object maskedBefore = masker.mask(before);
        Object maskedAfter = masker.mask(after);

        AUDIT_LOG.info(
                "audit actorUserId={} roleCode={} action={} targetType={} "
                        + "targetId={} before={} after={} result={} errorCode={} requestId={}",
                actorUserId,
                roleCode,
                action,
                targetType,
                targetId,
                maskedBefore,
                maskedAfter,
                success ? AuditEvent.SUCCESS : AuditEvent.FAILURE,
                errorCode,
                requestId
        );

        publisher.publish(new AuditEvent(
                serviceName + ":" + UUID.randomUUID(),
                requestId,
                Instant.now(),
                serviceName,
                actorUserId,
                roleCode,
                action,
                targetType,
                targetId == null ? null : String.valueOf(targetId),
                success ? AuditEvent.SUCCESS : AuditEvent.FAILURE,
                errorCode,
                maskedBefore,
                maskedAfter,
                currentClientIp(),
                currentUserAgent()
        ));
    }

    /**
     * 取当前操作者用户 ID。
     *
     * <p>身份只从已验签的认证上下文读取，不采信任何请求参数。JWT 的 subject 即用户 ID；
     * 认证缺失或 subject 不是数字时返回 null，由入库侧存空值。</p>
     *
     * @return 操作者用户 ID；无法确定时为 null
     */
    public Long currentActorUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            return null;
        }
        Object principal = authentication.getPrincipal();
        if (principal instanceof org.springframework.security.oauth2.jwt.Jwt jwt) {
            try {
                return Long.valueOf(jwt.getSubject());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }

    /**
     * 从当前认证信息的权限集合中取出首个带 {@code ROLE_} 前缀的角色编码。
     *
     * <p>不根据请求参数推断操作者角色；当前认证上下文缺失或没有角色权限时返回
     * {@code ANONYMOUS}，与该字段「未解析为匿名」的语义一致。</p>
     *
     * @return 角色编码；无法确定时返回 ANONYMOUS
     */
    private String currentRoleCode() {
        Authentication authentication = SecurityContextHolder
                .getContext()
                .getAuthentication();
        if (authentication == null || authentication.getAuthorities() == null) {
            return AuditEvent.ANONYMOUS;
        }
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            String name = authority.getAuthority();
            if (name != null && name.startsWith(ROLE_PREFIX)) {
                return name.substring(ROLE_PREFIX.length());
            }
        }
        return AuditEvent.ANONYMOUS;
    }

    /**
     * 取请求来源 IP。
     *
     * <p>经过网关或反向代理时 {@code remoteAddr} 是代理地址，因此优先取
     * {@code X-Forwarded-For} 的第一段。取不到时返回 null，不猜测。</p>
     *
     * @return 来源 IP；非 Web 线程或无法获取时为 null
     */
    private String currentClientIp() {
        HttpServletRequest request = currentRequest();
        if (request == null) {
            return null;
        }
        String forwarded = request.getHeader(FORWARDED_FOR_HEADER);
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            String first = comma > 0 ? forwarded.substring(0, comma) : forwarded;
            String trimmed = first.trim();
            if (!trimmed.isEmpty()) {
                return trimmed;
            }
        }
        return request.getRemoteAddr();
    }

    /**
     * 取客户端标识并按字段长度截断。
     *
     * @return User-Agent；非 Web 线程或为空时为 null
     */
    private String currentUserAgent() {
        HttpServletRequest request = currentRequest();
        if (request == null) {
            return null;
        }
        String agent = request.getHeader("User-Agent");
        if (agent == null || agent.isBlank()) {
            return null;
        }
        return agent.length() <= AuditEvent.USER_AGENT_MAX_LENGTH
                ? agent
                : agent.substring(0, AuditEvent.USER_AGENT_MAX_LENGTH);
    }

    /**
     * 取当前线程绑定的请求。
     *
     * @return 当前 HTTP 请求；定时任务或异步线程中为 null
     */
    private HttpServletRequest currentRequest() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            return servletAttributes.getRequest();
        }
        return null;
    }
}
