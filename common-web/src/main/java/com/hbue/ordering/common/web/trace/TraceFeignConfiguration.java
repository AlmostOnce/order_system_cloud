package com.hbue.ordering.common.web.trace;

import feign.RequestInterceptor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Feign 链路标识配置。
 *
 * <p>以全局 {@link RequestInterceptor} 的方式注册，作用域是当前应用内的所有 Feign 客户端，
 * 不需要逐个 {@code @FeignClient} 声明。放在 common-web 是因为各业务服务都会扫描
 * {@code com.hbue.ordering.common}，改一处即可覆盖全部服务。</p>
 *
 * <p>必须做条件装配：common-web 把 {@code spring-cloud-openfeign-core} 声明为
 * {@code provided}，不会传递给下游，因此 {@code audit-service} 这类只用 Stream、
 * 不用 Feign 的服务运行时没有 {@code feign.RequestInterceptor}。而它的启动类同样扫描
 * {@code com.hbue.ordering}，会加载本类；一旦 Spring 反射本类的 {@code @Bean} 方法，
 * 就会因缺少 Feign 而抛 {@code NoClassDefFoundError}，整个上下文起不来。
 * 条件注解用字符串形式声明 class，正是为了避免这次加载。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "feign.RequestInterceptor")
public class TraceFeignConfiguration {

    /**
     * 注册请求标识传递拦截器。
     *
     * @return Feign 请求拦截器
     */
    @Bean
    public RequestInterceptor requestIdFeignInterceptor() {
        return new RequestIdFeignInterceptor();
    }
}
