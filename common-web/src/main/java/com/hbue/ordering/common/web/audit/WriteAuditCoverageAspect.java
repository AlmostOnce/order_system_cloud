package com.hbue.ordering.common.web.audit;

import com.hbue.ordering.common.core.exception.BusinessException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpSession;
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
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.util.ClassUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.multipart.MultipartFile;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 写接口审计兜底：凡是改状态的 HTTP 接口，没有显式审计就自动补一条。
 *
 * <p>为什么需要兜底：全系统 85 个控制器、151 个写接口，靠人工逐个加 {@link Audited}
 * 必然遗漏——本轮改造就漏掉了「支付密码找回确认」这条能改支付密码的平行路径。
 * 安全相关的接口不能依赖「开发者记得加注解」，默认覆盖、显式豁免才是对的口径。</p>
 *
 * <p>不重复记录：已有 {@link Audited} 的接口由 {@link AuditAspect} 处理；已在 Service 层
 * 记录（能拿到更准确的前后状态）的接口标注 {@link AuditCoverageExempt}。两者都跳过。</p>
 *
 * <p>动作码由「控制器名 + 方法名」推导，规则见 {@link #actionCode(Class, Method)}：
 * {@code CartController#addItem} → {@code CART_ADD_ITEM}。这样无需维护一份几百行的动作码表，
 * 且新增写接口自动就有审计，不需要同步改任何配置。</p>
 *
 * <p>切面本身不抛异常：审计失败只写 AUDIT 告警，不能让业务失败。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 101)
public class WriteAuditCoverageAspect {

    /**
     * 审计事实通道。切面自身的异常也走这里。
     */
    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUDIT");

    /**
     * 动作码字段长度（库表 action VARCHAR(48)）。
     */
    private static final int ACTION_MAX_LENGTH = 48;

    /**
     * 目标类型字段长度（库表 target_type VARCHAR(32)）。
     */
    private static final int TARGET_TYPE_MAX_LENGTH = 32;

    /**
     * 控制器命名里的噪音词：它们不表达业务域，推导动作码时去掉。
     */
    private static final String[] NOISE_WORDS = {"Administration", "Management", "Internal", "Admin"};

    /**
     * 参数名发现器，依赖编译期 {@code -parameters}。
     */
    private final ParameterNameDiscoverer parameterNameDiscoverer = new DefaultParameterNameDiscoverer();

    /**
     * 审计记录器。
     */
    private final ManagementAuditLogger logger;

    /**
     * 创建兜底切面。
     *
     * @param logger 审计记录器
     */
    public WriteAuditCoverageAspect(ManagementAuditLogger logger) {
        this.logger = logger;
    }

    /**
     * 环绕所有控制器方法，只对未被显式审计的写接口补记录。
     *
     * @param joinPoint 连接点
     * @return 原方法返回值
     * @throws Throwable 原方法异常，原样传递
     */
    @Around("execution(* com.hbue.ordering..*Controller.*(..))")
    public Object around(ProceedingJoinPoint joinPoint) throws Throwable {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        Class<?> controller = ClassUtils.getUserClass(joinPoint.getTarget());
        if (!isWrite(method) || isAlreadyAudited(method)) {
            return joinPoint.proceed();
        }

        String action = actionCode(controller, method);
        try {
            Object result = joinPoint.proceed();
            record(joinPoint, controller, method, action, true, null);
            return result;
        } catch (Throwable error) {
            record(joinPoint, controller, method, action, false, errorCode(error));
            throw error;
        }
    }

    /**
     * 是否属于写接口。
     *
     * <p>只认四个写映射注解。项目里没有使用 {@code @RequestMapping(method = POST)} 的写法，
     * 因此不需要再解析 method 属性；若以后出现，这里也要同步补上，否则会形成新盲区。</p>
     *
     * @param method 控制器方法
     * @return 写接口时为 true
     */
    private boolean isWrite(Method method) {
        return hasAnnotation(method, PostMapping.class)
                || hasAnnotation(method, PutMapping.class)
                || hasAnnotation(method, PatchMapping.class)
                || hasAnnotation(method, DeleteMapping.class);
    }

    /**
     * 是否已有其它审计路径。
     *
     * @param method 控制器方法
     * @return 已有显式审计或豁免标记时为 true
     */
    private boolean isAlreadyAudited(Method method) {
        return hasAnnotation(method, Audited.class)
                || hasAnnotation(method, AuditCoverageExempt.class);
    }

    /**
     * 判断方法或其桥接方法上是否存在指定注解。
     *
     * @param method        方法
     * @param annotationType 注解类型
     * @return 存在时为 true
     */
    private boolean hasAnnotation(Method method, Class<? extends Annotation> annotationType) {
        return method.isAnnotationPresent(annotationType);
    }

    /**
     * 记录一条兜底审计。异常全部吞掉，只写告警。
     *
     * @param joinPoint  连接点
     * @param controller 控制器类
     * @param method     控制器方法
     * @param action     推导出的动作码
     * @param success    是否成功
     * @param errorCode  失败错误码
     */
    private void record(
            ProceedingJoinPoint joinPoint,
            Class<?> controller,
            Method method,
            String action,
            boolean success,
            String errorCode
    ) {
        try {
            logger.record(
                    logger.currentActorUserId(),
                    action,
                    targetType(controller),
                    targetId(joinPoint, method),
                    null,
                    snapshot(joinPoint, method),
                    success,
                    errorCode
            );
        } catch (RuntimeException ex) {
            AUDIT_LOG.warn("兜底审计记录失败 action={}", action, ex);
        }
    }

    /**
     * 由控制器名与方法名推导动作码。
     *
     * <p>控制器名去掉 {@code Controller} 与 {@code Administration/Internal/Management/Admin}
     * 之类的噪音词，方法名按驼峰拆词，最后用下划线连接并转大写。长度按库表字段收敛，
     * 超长时截断而不是丢弃——有动作码但不够精确，好过没有动作码。</p>
     *
     * @param controller 控制器类
     * @param method     控制器方法
     * @return 动作码，例如 {@code CART_ADD_ITEM}
     */
    private String actionCode(Class<?> controller, Method method) {
        String name = controller.getSimpleName();
        if (name.endsWith("Controller")) {
            name = name.substring(0, name.length() - "Controller".length());
        }
        for (String noise : NOISE_WORDS) {
            name = name.replace(noise, "");
        }
        String action = (toSnake(name) + "_" + toSnake(method.getName())).replaceAll("_+", "_");
        action = action.replaceAll("^_|_$", "");
        return action.length() > ACTION_MAX_LENGTH ? action.substring(0, ACTION_MAX_LENGTH) : action;
    }

    /**
     * 目标类型取控制器名，去掉末尾的 Controller。
     *
     * @param controller 控制器类
     * @return 目标类型
     */
    private String targetType(Class<?> controller) {
        String name = controller.getSimpleName();
        if (name.endsWith("Controller")) {
            name = name.substring(0, name.length() - "Controller".length());
        }
        String type = toSnake(name).replaceAll("_+", "_");
        return type.length() > TARGET_TYPE_MAX_LENGTH
                ? type.substring(0, TARGET_TYPE_MAX_LENGTH)
                : type;
    }

    /**
     * 驼峰转下划线大写。
     *
     * @param value 原始名字
     * @return 下划线大写形式
     */
    private String toSnake(String value) {
        String replaced = value.replaceAll("([a-z0-9])([A-Z])", "$1_$2")
                .replaceAll("[^A-Za-z0-9]+", "_");
        return replaced.toUpperCase(Locale.ROOT);
    }

    /**
     * 从方法参数里挑一个目标标识。
     *
     * <p>优先取名字含 id/uuid/key/no 的简单标量；找不到就不填。宁可 target_id 为空，
     * 也不要把请求体当成 ID 塞进 64 字符的字段里。</p>
     *
     * @param joinPoint 连接点
     * @param method    控制器方法
     * @return 目标标识或 null
     */
    private String targetId(ProceedingJoinPoint joinPoint, Method method) {
        String[] names = parameterNameDiscoverer.getParameterNames(method);
        Object[] args = joinPoint.getArgs();
        if (names == null) {
            return null;
        }
        for (int i = 0; i < names.length && i < args.length; i++) {
            Object arg = args[i];
            String name = names[i].toLowerCase(Locale.ROOT);
            if (arg == null || !(arg instanceof CharSequence || arg instanceof Number)) {
                continue;
            }
            if (name.contains("id") || name.contains("uuid") || name.contains("key") || name.contains("no")) {
                String text = String.valueOf(arg);
                return text.length() > 64 ? text.substring(0, 64) : text;
            }
        }
        return null;
    }

    /**
     * 采集入参快照。
     *
     * <p>跳过请求/响应/会话/凭证/上传文件这类对象——它们要么序列化后巨大，要么含明文凭据。
     * 其余参数（含 DTO）交给 {@link AuditMasker} 做字段级脱敏与截断，与 {@link Audited}
     * 路径保持同一口径。</p>
     *
     * @param joinPoint 连接点
     * @param method    控制器方法
     * @return 参数映射；无可用参数时为 null
     */
    private Map<String, Object> snapshot(ProceedingJoinPoint joinPoint, Method method) {
        String[] names = parameterNameDiscoverer.getParameterNames(method);
        Object[] args = joinPoint.getArgs();
        Map<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            Object arg = args[i];
            if (skip(arg)) {
                continue;
            }
            String name = names != null && i < names.length ? names[i] : "arg" + i;
            values.put(name, arg);
        }
        return values.isEmpty() ? null : values;
    }

    /**
     * 判断参数是否不应进入审计快照。
     *
     * @param arg 参数值
     * @return 需要跳过时为 true
     */
    private boolean skip(Object arg) {
        return arg == null
                || arg instanceof ServletRequest
                || arg instanceof ServletResponse
                || arg instanceof HttpSession
                || arg instanceof Principal
                || arg instanceof Jwt
                || arg instanceof MultipartFile;
    }

    /**
     * 取失败原因的错误码，口径与 {@link AuditAspect} 一致。
     *
     * @param error 异常
     * @return 错误码
     */
    private String errorCode(Throwable error) {
        if (error instanceof BusinessException business && business.getErrorCode() != null) {
            return business.getErrorCode().code();
        }
        return error.getClass().getSimpleName();
    }
}
