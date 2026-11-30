package com.hbue.ordering.common.web.trace;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * 请求串联标识过滤器。
 *
 * <p>为每个进入服务的请求准备一个 {@code requestId}：优先沿用网关透传的
 * {@code X-Request-Id}，缺失时自行生成。标识同时写入 MDC 与响应头，
 * 使审计行、业务日志与上游调用链能用同一个值对齐。</p>
 *
 * <p>各服务独立生成也能工作，但只有透传才能把「管理端一次点击 → 网关 → 业务服务」
 * 串成一条线，因此网关侧同样需要补透传。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestIdFilter extends OncePerRequestFilter {

    /**
     * 请求头名称。
     */
    public static final String HEADER = "X-Request-Id";

    /**
     * MDC 中的键名，与审计行、日志 pattern 保持一致。
     */
    public static final String MDC_KEY = "requestId";

    /**
     * 在请求进入时建立标识，结束时清理，避免线程复用导致标识串到下一个请求。
     *
     * @param request     HTTP 请求
     * @param response    HTTP 响应
     * @param filterChain 过滤器链
     * @throws ServletException 下游过滤器异常
     * @throws IOException      下游 IO 异常
     */
    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String requestId = request.getHeader(HEADER);
        if (requestId == null || requestId.isBlank()) {
            requestId = UUID.randomUUID().toString().replace("-", "");
        }
        MDC.put(MDC_KEY, requestId);
        response.setHeader(HEADER, requestId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            // 线程池复用必须以 finally 清理，否则下一个请求会继承前一个的标识。
            MDC.remove(MDC_KEY);
        }
    }
}
