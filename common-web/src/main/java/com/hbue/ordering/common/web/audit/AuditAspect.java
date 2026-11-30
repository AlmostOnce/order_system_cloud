package com.hbue.ordering.common.web.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hbue.ordering.common.core.exception.BusinessException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.Ordered;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.core.annotation.Order;
import org.springframework.expression.Expression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * {@link Audited} 的采集切面。
 *
 * <p>身份、结果、错误码、请求标识、IP 与 User-Agent 全部在这里取，业务方法不感知审计。
 * 切面本身不抛异常：审计记录失败只写一条 AUDIT 告警，不能反过来让业务失败。</p>
 *
 * <p>优先级设为最高的一档（仅次于安全与事务的最外层），让越权与事务回滚也能被记成失败：
 * 如果切面在方法安全之内，{@code @PreAuthorize} 拒绝的请求根本进不来，越权尝试就查不到。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 100)
public class AuditAspect {

    /**
     * 审计事实通道。切面自身的异常也走这里，便于按通道排查。
     */
    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUDIT");

    /**
     * 入参快照的字符上限。审计是给排障看的，不是备份业务数据。
     */
    private static final int MAX_SNAPSHOT_LENGTH = 4000;

    /**
     * 脱敏后的占位值。
     */
    private static final String MASK = "***";

    /**
     * Spring Security 角色前缀。
     */
    private static final String ROLE_PREFIX = "ROLE_";

    /**
     * 需要按名脱敏的字段关键字。
     */
    private static final String[] SENSITIVE_WORDS = {"password", "passwd", "secret", "token", "credential"};

    /**
     * 审计记录器。
     */
    private final ManagementAuditLogger logger;

    /**
     * 序列化入参快照。
     */
    private final ObjectMapper objectMapper;

    /**
     * SpEL 解析器，用于求 {@link Audited#targetId()}。
     */
    private final SpelExpressionParser expressionParser = new SpelExpressionParser();

    /**
     * 参数名发现器：编译时保留 {@code -parameters} 即可得到真实参数名。
     */
    private final ParameterNameDiscoverer parameterNameDiscoverer = new DefaultParameterNameDiscoverer();

    /**
     * 创建切面。
     *
     * @param logger       审计记录器
     * @param objectMapper JSON 序列化器
     */
    public AuditAspect(ManagementAuditLogger logger, ObjectMapper objectMapper) {
        this.logger = logger;
        this.objectMapper = objectMapper;
    }

    /**
     * 环绕被标注的方法，成功与失败各记一条。
     *
     * @param joinPoint 连接点
     * @param audited   方法上的审计声明
     * @return 原方法返回值
     * @throws Throwable 原方法抛出的异常，原样向上传递
     */
    @Around("@annotation(audited)")
    public Object around(ProceedingJoinPoint joinPoint, Audited audited) throws Throwable {
        if (!shouldRecord(audited)) {
            return joinPoint.proceed();
        }
        try {
            Object result = joinPoint.proceed();
            record(joinPoint, audited, true, null);
            return result;
        } catch (Throwable error) {
            record(joinPoint, audited, false, errorCode(error));
            throw error;
        }
    }

    /**
     * 判断当前操作者是否落在需要记录的角色集合里。
     *
     * <p>用于「学生也能调、但只有管理角色操作才值得留痕」的接口；声明为空表示不限角色。</p>
     *
     * @param audited 审计声明
     * @return 需要记录时为 true
     */
    private boolean shouldRecord(Audited audited) {
        String[] required = audited.roles();
        if (required.length == 0) {
            return true;
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            return false;
        }
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            String name = authority.getAuthority();
            if (name != null && name.startsWith(ROLE_PREFIX)) {
                name = name.substring(ROLE_PREFIX.length());
            }
            for (String role : required) {
                if (role.equals(name)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 记录一次审计。任何异常都在本方法内吞掉，避免审计反过来影响业务结果。
     *
     * @param joinPoint 连接点
     * @param audited   审计声明
     * @param success   业务是否成功
     * @param errorCode 失败时的错误码
     */
    private void record(ProceedingJoinPoint joinPoint, Audited audited, boolean success, String errorCode) {
        try {
            logger.record(
                    logger.currentActorUserId(),
                    audited.action(),
                    audited.targetType(),
                    targetId(joinPoint, audited),
                    null,
                    audited.snapshot() ? snapshot(joinPoint) : null,
                    success,
                    errorCode
            );
        } catch (RuntimeException ex) {
            AUDIT_LOG.warn("审计切面记录失败 action={}", audited.action(), ex);
        }
    }

    /**
     * 解析目标标识。
     *
     * @param joinPoint 连接点
     * @param audited   审计声明
     * @return 目标标识；未声明或求值失败时为 null
     */
    private String targetId(ProceedingJoinPoint joinPoint, Audited audited) {
        String expression = audited.targetId();
        if (expression == null || expression.isBlank()) {
            return null;
        }
        if (!expression.startsWith("#")) {
            return expression;
        }
        try {
            MethodSignature signature = (MethodSignature) joinPoint.getSignature();
            StandardEvaluationContext context = new StandardEvaluationContext();
            String[] names = parameterNameDiscoverer.getParameterNames(signature.getMethod());
            Object[] args = joinPoint.getArgs();
            if (names != null) {
                for (int i = 0; i < names.length && i < args.length; i++) {
                    context.setVariable(names[i], args[i]);
                }
            }
            Expression parsed = expressionParser.parseExpression(expression);
            Object value = parsed.getValue(context);
            return value == null ? null : String.valueOf(value);
        } catch (RuntimeException ex) {
            // 表达式写错属于开发期问题，记录时置空即可，不能因此让管理操作失败。
            AUDIT_LOG.warn("审计目标标识求值失败 expression={}", expression, ex);
            return null;
        }
    }

    /**
     * 构造入参快照。
     *
     * <p>跳过请求、响应与 JWT 这类对象——它们序列化后要么巨大要么无意义；
     * 参数名命中敏感关键字的直接脱敏。</p>
     *
     * @param joinPoint 连接点
     * @return 截断后的 JSON；无可用参数时为 null
     */
    private String snapshot(ProceedingJoinPoint joinPoint) {
        try {
            MethodSignature signature = (MethodSignature) joinPoint.getSignature();
            String[] names = parameterNameDiscoverer.getParameterNames(signature.getMethod());
            Object[] args = joinPoint.getArgs();
            Map<String, Object> values = new LinkedHashMap<>();
            for (int i = 0; i < args.length; i++) {
                Object arg = args[i];
                if (arg == null || arg instanceof ServletRequest || arg instanceof ServletResponse
                        || arg instanceof Jwt) {
                    continue;
                }
                String name = names != null && i < names.length ? names[i] : "arg" + i;
                values.put(name, sensitive(name) ? MASK : arg);
            }
            if (values.isEmpty()) {
                return null;
            }
            String json = objectMapper.writeValueAsString(values);
            return json.length() <= MAX_SNAPSHOT_LENGTH ? json : json.substring(0, MAX_SNAPSHOT_LENGTH);
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            AUDIT_LOG.warn("审计入参快照序列化失败", ex);
            return null;
        }
    }

    /**
     * 判断参数名是否命中敏感关键字。
     *
     * @param name 参数名
     * @return 需要脱敏时为 true
     */
    private boolean sensitive(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String word : SENSITIVE_WORDS) {
            if (lower.contains(word)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 取失败原因的错误码。
     *
     * <p>业务异常取 {@link com.hbue.ordering.common.core.error.ErrorCode#code()}，与响应体里的
     * code 一致；其他异常取类名，便于区分是参数校验、状态机拒绝还是基础设施故障。</p>
     *
     * @param error 方法抛出的异常
     * @return 错误码
     */
    private String errorCode(Throwable error) {
        if (error instanceof BusinessException business && business.getErrorCode() != null) {
            return business.getErrorCode().code();
        }
        return error.getClass().getSimpleName();
    }
}
