package com.hbue.ordering.statistics.config;

import com.hbue.ordering.common.redis.RedisOperationsService;
import com.hbue.ordering.common.web.security.JwtUserIdentity;
import com.hbue.ordering.statistics.security.StatisticsSecurityErrorHandler;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ResourceLoader;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

import java.io.InputStream;
import java.security.interfaces.RSAPublicKey;
import java.util.List;
import java.util.Objects;

/**
 * 统计服务资源服务器安全策略。
 *
 * <p>接口只允许通过 RSA 签名、issuer、有效期和 Redis 黑名单校验的 JWT；方法级 CUSTOMER 授权再限制学生数据入口。
 * Redis 黑名单状态无法确认时拒绝请求，不以可用性为由放过已注销令牌。</p>
 */
@Configuration
@EnableMethodSecurity
public class StatisticsSecurityConfig {
    /**
     * 无状态过滤链只开放健康检查、接口文档和带登录态的统计接口，其余路径默认拒绝。
     */
    @Bean
    SecurityFilterChain statisticsSecurity(HttpSecurity http, JwtAuthenticationConverter converter,
                                           StatisticsSecurityErrorHandler errors) throws Exception {
        return http.csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(form -> form.disable()).httpBasic(basic -> basic.disable())
                .exceptionHandling(handler -> handler.authenticationEntryPoint(errors).accessDeniedHandler(errors))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        // 内部统计入口由 handler 再校验 X-Internal-Token，不转发至 API 网关。
                        // 审计事件的消费与落库已迁到 audit-service，本服务不再有审计接收入口。
                        .requestMatchers("/internal/statistics/**").permitAll()
                        .requestMatchers("/statistics/**").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(oauth -> oauth.authenticationEntryPoint(errors).accessDeniedHandler(errors)
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(converter)))
                .build();
    }

    /**
     * 把 JWT 的 roles 声明映射为 Spring Security 的 ROLE_*，与其他用户端服务一致。
     */
    @Bean
    JwtAuthenticationConverter statisticsJwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("roles");
        authorities.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }

    /**
     * 验签后再检查 jti 黑名单，并把公开 UUID 解析为内部用户主键；任何身份或 Redis 故障按无效令牌处理。
     *
     * <p>访问令牌的 sub 只含公开 UUID，不能直接当作内部用户 ID。管理端报表需要按内部主键
     * 查询数据范围，因此必须与订单服务一致，在验签和黑名单校验通过后调用
     * {@link JwtUserIdentity#toInternalPrincipal} 生成服务端认证主体。</p>
     */
    @Bean
    JwtDecoder statisticsJwtDecoder(ResourceLoader resources,
                                    @Value("${security.jwt.public-key-location}") String keyLocation,
                                    @Value("${security.jwt.issuer}") String issuer,
                                    @Value("${security.jwt.blacklist-key-prefix:auth:access-token:blacklist:}") String blacklistPrefix,
                                    RedisOperationsService redis,
                                    JwtUserIdentity userIdentity) {
        try (InputStream input = resources.getResource(keyLocation).getInputStream()) {
            RSAPublicKey key = Objects.requireNonNull(RsaKeyConverters.x509().convert(input), "RSA 公钥不能为空");
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(key).build();
            decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
            return token -> {
                Jwt verified = decoder.decode(token);
                if (verified.getId() == null || verified.getId().isBlank()) throw invalidToken("访问令牌缺少 jti 声明");
                try {
                    if (!Boolean.FALSE.equals(redis.hasKey(blacklistPrefix + verified.getId())))
                        throw invalidToken("访问令牌已注销或状态无法确认");
                } catch (JwtException exception) {
                    throw exception;
                } catch (RuntimeException exception) {
                    throw new JwtException("无法校验访问令牌黑名单", exception);
                }
                // 校验通过的公开身份再解析为内部用户主键；失败时抛 JwtException 拒绝请求。
                return userIdentity.toInternalPrincipal(verified);
            };
        } catch (Exception exception) {
            throw new IllegalStateException("读取统计服务 JWT RSA 公钥失败", exception);
        }
    }

    /**
     * 使用标准 OAuth 错误码表示令牌无效，避免把黑名单存储细节泄露给客户端。
     */
    private JwtValidationException invalidToken(String description) {
        OAuth2Error error = new OAuth2Error("invalid_token", description, null);
        return new JwtValidationException(description, List.of(error));
    }
}
