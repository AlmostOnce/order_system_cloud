package com.hbue.ordering.gateway.filter;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.UUID;

/**
 * 请求串联标识网关过滤器。
 *
 * <p>为每个进入网关的请求确定一个 {@code X-Request-Id}：优先沿用上游（nginx 或客户端）
 * 透传的值，缺失时生成 32 位无横线 UUID。标识同时写回请求头与响应头，下游服务由
 * {@code common-web} 的 RequestIdFilter 读取并放入 MDC，审计行与业务日志因此可以对齐。</p>
 *
 * <p>为什么必须在网关做：各业务服务各自生成标识也能工作，但那样同一次点击在
 * 「网关 → 订单 → 用户」三段里是三个不同的值，日志无法串联，审计表里的 request_id
 * 也只能定位到单个服务内部。</p>
 *
 * <p>顺序设为最高优先级：限流过滤器是 {@code HIGHEST_PRECEDENCE + 100}，本过滤器必须先于
 * 它执行，否则被限流拒绝的请求不会带上标识，最需要排查的那批请求反而查不到。</p>
 *
 * <p>不在这里写 MDC：Gateway 是 WebFlux，请求会在事件循环线程间切换，ThreadLocal 形式的
 * MDC 无法可靠跟随；网关自身日志的 requestId 由响应头与访问日志体现，业务日志的串联
 * 由下游 servlet 服务的过滤器负责。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Component
public class RequestIdGlobalFilter implements GlobalFilter, Ordered {

    /**
     * 本类日志对象。
     */
    private static final Logger LOGGER = LoggerFactory.getLogger(RequestIdGlobalFilter.class);

    /**
     * 请求头名称，与 common-web 的 RequestIdFilter 保持一致。
     */
    public static final String HEADER = "X-Request-Id";

    /**
     * 标识最大长度，与审计表 request_id 列宽一致；超长直接截断，避免下游截断后两处不一致。
     */
    private static final int MAX_LENGTH = 64;

    /**
     * 为请求补齐串联标识并写回响应头。
     *
     * @param exchange 当前请求与响应
     * @param chain    网关过滤器链
     * @return 继续处理请求的结果
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String requestId = exchange.getRequest().getHeaders().getFirst(HEADER);

        // 上游传来的值可能被伪造或超长：只接受非空且长度合规的值，其余一律重新生成。
        if (requestId == null || requestId.isBlank() || requestId.length() > MAX_LENGTH) {
            requestId = UUID.randomUUID().toString().replace("-", "");
        }

        // 下游服务通过请求头读取该值，必须写进转发的请求里，而不是只放在响应上。
        ServerHttpRequest request = exchange.getRequest()
                .mutate()
                .header(HEADER, requestId)
                .build();

        // 响应头回显，便于前端、网关日志与业务日志用同一个值对账。
        exchange.getResponse().getHeaders().set(HEADER, requestId);

        LOGGER.debug("请求标识已确定 requestId={} path={}", requestId, exchange.getRequest().getURI().getPath());

        return chain.filter(exchange.mutate().request(request).build());
    }

    /**
     * 最高优先级，先于限流与路由过滤器执行。
     *
     * @return 过滤器顺序
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
