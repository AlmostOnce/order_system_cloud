package com.hbue.ordering.gateway.filter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.error.ErrorCode;
import com.hbue.ordering.common.response.ApiResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.filter.ratelimit.RateLimiter;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Signal;

import java.nio.charset.StandardCharsets;

/**
 * 已登录用户的写接口通用限流过滤器。
 *
 * <p>登录限流只覆盖 {@code POST /api/auth/login}，工单、评论、聊天、领券、退款申请等写接口
 * 此前没有任何频率上限。一个脚本账号就能用极低代价刷爆商家待办、人为拉高或拉低菜品评分，
 * 而且不需要越权——这正是通用限流要堵的口子。</p>
 *
 * <p><b>限流键是用户身份，不是 IP。</b>校园网出口 IP 高度集中，用 IP 会让整栋宿舍楼共享一个额度，
 * 正常用户被误伤；用 JWT 的 {@code sub}（用户公开 UUID）才能按人计数。没有身份的请求由安全链
 * 先行拒绝，本过滤器不处理。</p>
 *
 * <p><b>分桶：</b>互动类（评论、聊天、工单）走消耗更高的令牌桶，其他写接口走通用桶。
 * 阈值是上线初期的保守值，需要按真实用户规模标定。</p>
 *
 * <p>Redis 不可用时与登录限流保持一致采取 fail-closed：返回 503 而不是放行。
 * 本系统登录、购物车、通知都依赖同一 Redis，Redis 不可用本来就不具备完整服务能力。</p>
 *
 * @author order-system
 * @date 2026-12-11
 */
@Component
public class WriteRateLimitGlobalFilter implements GlobalFilter, Ordered {

    /**
     * 日志记录器：只记录桶名与错误类型，不记录令牌或请求体。
     */
    private static final Logger LOGGER = LoggerFactory.getLogger(WriteRateLimitGlobalFilter.class);

    /**
     * 登录路径由专用过滤器处理，这里跳过，避免同一次登录消耗两份额度。
     */
    private static final String LOGIN_PATH = "/api/auth/login";

    /**
     * 通用写接口的桶标识。
     */
    private static final String GENERAL_BUCKET = "write-general";

    /**
     * 互动类写接口的桶标识。
     */
    private static final String INTERACTION_BUCKET = "write-interaction";

    /**
     * 通用写接口限流器。
     */
    private final RedisRateLimiter generalLimiter;

    /**
     * 互动类写接口限流器。
     */
    private final RedisRateLimiter interactionLimiter;

    /**
     * JSON 序列化工具。
     */
    private final ObjectMapper objectMapper;

    /**
     * 创建写接口限流过滤器。
     *
     * @param generalLimiter     通用写接口限流器
     * @param interactionLimiter 互动类写接口限流器
     * @param objectMapper       JSON 序列化工具
     */
    public WriteRateLimitGlobalFilter(
            @Qualifier("generalWriteRedisRateLimiter") RedisRateLimiter generalLimiter,
            @Qualifier("interactionWriteRedisRateLimiter") RedisRateLimiter interactionLimiter,
            ObjectMapper objectMapper
    ) {
        this.generalLimiter = generalLimiter;
        this.interactionLimiter = interactionLimiter;
        this.objectMapper = objectMapper;
    }

    /**
     * 对已认证的写请求执行令牌桶检查。
     *
     * @param exchange 当前请求和响应交换对象
     * @param chain    Gateway 过滤器链
     * @return 响应式处理结果
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!isWriteApiRequest(exchange)) return chain.filter(exchange);
        // 在安全链之后读取 principal：SecurityWebFilterChain 的顺序早于本过滤器，
        // 因此这里拿到的就是已验签 JWT 对应的身份，不需要自己解析令牌。
        return exchange.getPrincipal()
                .flatMap(principal -> {
                    if (!(principal instanceof JwtAuthenticationToken authentication))
                        return chain.filter(exchange);
                    String userKey = authentication.getToken().getSubject();
                    if (userKey == null || userKey.isBlank()) return chain.filter(exchange);
                    return applyLimit(exchange, chain, userKey);
                })
                // 匿名请求由安全链返回 401，这里不重复造错误响应。
                .switchIfEmpty(Mono.defer(() -> chain.filter(exchange)));
    }

    /**
     * 设置过滤器顺序：必须晚于 Spring Security（默认顺序 -100）才能读到 principal，
     * 同时早于路由转发，确保超限请求不会到达业务服务。
     *
     * @return 过滤器顺序
     */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE - 100;
    }

    /**
     * 判断是否是需要限流的写请求。
     *
     * @param exchange 当前请求和响应交换对象
     * @return 写方法且路径在 /api/ 下时返回 true
     */
    private boolean isWriteApiRequest(ServerWebExchange exchange) {
        HttpMethod method = exchange.getRequest().getMethod();
        // 显式列出写方法，避免依赖版本相关的 HttpMethod.isWriteOnly() 判断。
        if (method != HttpMethod.POST && method != HttpMethod.PUT
                && method != HttpMethod.PATCH && method != HttpMethod.DELETE) return false;
        String path = exchange.getRequest().getURI().getRawPath();
        if (path == null || !path.startsWith("/api/")) return false;
        return !LOGIN_PATH.equals(path);
    }

    /**
     * 按路径选择令牌桶并执行检查。
     *
     * @param exchange 请求交换对象
     * @param chain    过滤器链
     * @param userKey  用户公开 UUID
     * @return 检查结果对应的处理流程
     */
    private Mono<Void> applyLimit(ServerWebExchange exchange, GatewayFilterChain chain, String userKey) {
        String path = exchange.getRequest().getURI().getRawPath();
        boolean interaction = isInteractionPath(path);
        RedisRateLimiter limiter = interaction ? interactionLimiter : generalLimiter;
        String bucket = interaction ? INTERACTION_BUCKET : GENERAL_BUCKET;
        return Mono.defer(() -> limiter.isAllowed(bucket, userKey))
                .materialize()
                .flatMap(signal -> handleSignal(exchange, chain, bucket, signal));
    }

    /**
     * 互动类写接口：评论、聊天、客服工单。
     *
     * <p>按路径开头匹配，而不是精确路径：这些服务下的子路径同样是写操作，
     * 漏掉一个就等于留了一个无限刷的入口。</p>
     *
     * @param path 请求路径
     * @return 互动类路径返回 true
     */
    private boolean isInteractionPath(String path) {
        return path.startsWith("/api/comments")
                || path.startsWith("/api/chat")
                || path.startsWith("/api/support");
    }

    /**
     * 处理令牌桶信号：异常与空结果都按不可用拒绝，避免限流静默失效。
     *
     * @param exchange 请求交换对象
     * @param chain    过滤器链
     * @param bucket   桶标识
     * @param signal   限流结果信号
     * @return 响应式处理结果
     */
    private Mono<Void> handleSignal(ServerWebExchange exchange, GatewayFilterChain chain,
                                    String bucket, Signal<RateLimiter.Response> signal) {
        if (signal.isOnError()) {
            LOGGER.warn("Gateway 写接口限流检查失败，bucket={}，按 fail-closed 拒绝", bucket, signal.getThrowable());
            return writeFailure(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                    CommonErrorCode.SERVICE_UNAVAILABLE, "服务暂不可用，请稍后再试");
        }
        if (!signal.hasValue()) {
            LOGGER.warn("Gateway 写接口限流器未返回结果，bucket={}，按不可用拒绝", bucket);
            return writeFailure(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                    CommonErrorCode.SERVICE_UNAVAILABLE, "服务暂不可用，请稍后再试");
        }
        RateLimiter.Response response = signal.get();
        if (response.isAllowed()) return chain.filter(exchange);
        return writeFailure(exchange, HttpStatus.TOO_MANY_REQUESTS,
                CommonErrorCode.TOO_MANY_REQUESTS, "操作过于频繁，请稍后再试");
    }

    /**
     * 写入项目统一格式的错误响应。
     *
     * @param exchange  请求交换对象
     * @param status    HTTP 状态码
     * @param errorCode 项目错误码
     * @param message   面向用户的提示
     * @return 响应写入完成信号
     */
    private Mono<Void> writeFailure(ServerWebExchange exchange, HttpStatus status,
                                    ErrorCode errorCode, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(new MediaType(
                MediaType.APPLICATION_JSON.getType(),
                MediaType.APPLICATION_JSON.getSubtype(),
                StandardCharsets.UTF_8
        ));
        try {
            byte[] body = objectMapper.writeValueAsBytes(ApiResponse.failure(errorCode, message));
            return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
        } catch (JsonProcessingException exception) {
            return Mono.error(exception);
        }
    }
}
