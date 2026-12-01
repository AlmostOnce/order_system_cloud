package com.hbue.ordering.audit.config;

import com.hbue.ordering.audit.security.AuditSecurityErrorHandler;
import com.hbue.ordering.common.redis.RedisOperationsService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ResourceLoader;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

import java.io.InputStream;
import java.security.interfaces.RSAPublicKey;
import java.util.List;
import java.util.Objects;

/**
 * 审计服务资源服务器安全策略。
 *
 * <p>与统计服务的关键差别：<b>不回查 user-service</b>。审计查询只判断角色是否为
 * {@code SYSTEM_ADMIN}，不需要把令牌里的公开 UUID 解析成内部用户主键，因此少一个
 * 跨服务依赖、少一个故障点，本服务也就完全不依赖任何业务服务。</p>
 *
 * <p>路径上只开放健康检查、接口文档与 {@code /audit/**}；{@code /audit/**} 内部再由
 * 方法级注解限制为系统管理员，其余路径一律拒绝。</p>
 *
 * <p>令牌校验除签名、issuer、有效期外还要查 Redis 注销黑名单：黑名单状态无法确认时
 * 按无效令牌处理，不以可用性为由放过已注销令牌。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@Configuration
@EnableMethodSecurity
public class AuditSecurityConfig {

    /**
     * 无状态过滤链：不建会话、不开表单登录与 Basic，错误统一走项目的 ApiResponse 结构。
     *
     * @param http      HttpSecurity 构建器
     * @param converter roles 声明到 ROLE_* 的映射器
     * @param errors    401/403 响应写出器
     * @return 安全过滤链
     * @throws Exception 构建失败
     */
    @Bean
    SecurityFilterChain auditSecurity(HttpSecurity http, JwtAuthenticationConverter converter,
                                      AuditSecurityErrorHandler errors) throws Exception {
        return http.csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(form -> form.disable()).httpBasic(basic -> basic.disable())
                .exceptionHandling(handler -> handler.authenticationEntryPoint(errors).accessDeniedHandler(errors))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**",
                                "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers("/audit/**").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(oauth -> oauth.authenticationEntryPoint(errors).accessDeniedHandler(errors)
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(converter)))
                .build();
    }

    /**
     * 把 JWT 的 {@code roles} 声明映射为 Spring Security 的 {@code ROLE_*}，
     * 与其余服务保持一致，控制器上才能用 {@code hasRole('SYSTEM_ADMIN')}。
     *
     * @return 认证转换器
     */
    @Bean
    JwtAuthenticationConverter auditJwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("roles");
        authorities.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }

    /**
     * 验签后追加 jti 黑名单校验；任何身份或 Redis 故障按无效令牌处理。
     *
     * <p>不调用 {@code JwtUserIdentity}：审计查询按角色鉴权，不做数据范围过滤，
     * 也就用不到内部用户主键。</p>
     *
     * @param resources       资源加载器，用于读取 RSA 公钥
     * @param keyLocation     公钥位置
     * @param issuer          签发方
     * @param blacklistPrefix 注销令牌的 Redis 键前缀
     * @param redis           Redis 操作封装
     * @return 带黑名单校验的解码器
     */
    @Bean
    JwtDecoder auditJwtDecoder(ResourceLoader resources,
                               @Value("${security.jwt.public-key-location}") String keyLocation,
                               @Value("${security.jwt.issuer}") String issuer,
                               @Value("${security.jwt.blacklist-key-prefix:auth:access-token:blacklist:}") String blacklistPrefix,
                               RedisOperationsService redis) {
        try (InputStream input = resources.getResource(keyLocation).getInputStream()) {
            RSAPublicKey key = Objects.requireNonNull(RsaKeyConverters.x509().convert(input), "RSA 公钥不能为空");
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(key).build();
            decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
            return token -> {
                Jwt verified = decoder.decode(token);
                if (verified.getId() == null || verified.getId().isBlank()) {
                    throw invalidToken("访问令牌缺少 jti 声明");
                }
                try {
                    // 只有在键明确不存在时才放行；查询失败同样视为「无法确认」。
                    if (!Boolean.FALSE.equals(redis.hasKey(blacklistPrefix + verified.getId()))) {
                        throw invalidToken("访问令牌已注销或状态无法确认");
                    }
                } catch (JwtException exception) {
                    throw exception;
                } catch (RuntimeException exception) {
                    throw new JwtException("无法校验访问令牌黑名单", exception);
                }
                return verified;
            };
        } catch (Exception exception) {
            throw new IllegalStateException("读取审计服务 JWT RSA 公钥失败", exception);
        }
    }

    /**
     * 用标准 OAuth 错误码表示令牌无效，避免把黑名单存储细节泄露给客户端。
     *
     * @param description 对外可读的错误描述
     * @return 令牌校验异常
     */
    private JwtValidationException invalidToken(String description) {
        return new JwtValidationException(description, List.of(new OAuth2Error("invalid_token", description, null)));
    }
}
