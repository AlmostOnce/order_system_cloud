package com.hbue.ordering.common.web.feign;

import com.fasterxml.jackson.databind.ObjectMapper;
import feign.codec.ErrorDecoder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 远程错误解码器的自动装配入口。
 *
 * <p>本类由各服务启动类的组件扫描加载（{@code scanBasePackages} 均包含
 * {@code com.hbue.ordering}），因此无需在 common-web 中声明
 * {@code spring.factories} 或自动配置清单。</p>
 *
 * <p>条件注解用字符串形式声明 class，避免在未引入 Feign 的服务
 * （如 file-service、stock-service）上因类加载失败导致启动异常。</p>
 *
 * <p>覆盖机制：主上下文中的 {@code ErrorDecoder} 会先于 Feign 子上下文的
 * {@code FeignClientsConfiguration} 注册，后者自带 {@code @ConditionalOnMissingBean}，
 * 因此这里的实现对所有 Feign 客户端全局生效，客户端无需逐个配置。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "feign.codec.ErrorDecoder")
public class RemoteErrorDecoderConfiguration {

    /**
     * 注册全局 Feign 错误解码器。
     *
     * <p>保留 {@code @ConditionalOnMissingBean}：若某个服务需要定制解码行为，
     * 自行声明 {@code ErrorDecoder} 即可覆盖，不必修改本类。</p>
     *
     * @param objectMapper 统一响应体解析器
     * @return 远程错误解码器
     */
    @Bean
    @ConditionalOnMissingBean(ErrorDecoder.class)
    public ErrorDecoder remoteErrorDecoder(ObjectMapper objectMapper) {
        return new RemoteErrorDecoder(objectMapper);
    }
}
