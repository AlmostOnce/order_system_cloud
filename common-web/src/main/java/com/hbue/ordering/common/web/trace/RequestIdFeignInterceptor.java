package com.hbue.ordering.common.web.trace;

import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.slf4j.MDC;

/**
 * Feign 调用携带请求串联标识。
 *
 * <p>把当前线程 MDC 中的 {@code requestId} 写入下游请求头，使「A 服务 → B 服务」的
 * 业务日志与审计行能对上同一个值。不引入该拦截器时，B 服务的 RequestIdFilter 找不到
 * 请求头，会自行生成新值，链路在服务边界处断开。</p>
 *
 * <p>MDC 为空时直接跳过，不做兜底生成：定时任务、MQ 消费线程、异步线程本来就没有
 * 请求上下文，此时生成一个随机值只会制造「看似能串联」的假象。这类场景需要业务显式
 * 传递标识，而不是由拦截器猜测。</p>
 *
 * <p>只追加请求头，不修改已有头、不参与认证：Bearer Token 的传递由各服务自己的
 * 拦截器负责，两者职责不重叠，可以同时存在。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
public class RequestIdFeignInterceptor implements RequestInterceptor {

    /**
     * 把 MDC 中的请求标识写入 Feign 请求头。
     *
     * @param template 待发送的请求模板
     */
    @Override
    public void apply(RequestTemplate template) {
        String requestId = MDC.get(RequestIdFilter.MDC_KEY);
        if (requestId == null || requestId.isBlank()) {
            return;
        }
        template.header(RequestIdFilter.HEADER, requestId);
    }
}
