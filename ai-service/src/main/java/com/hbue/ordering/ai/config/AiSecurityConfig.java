package com.hbue.ordering.ai.config;

import com.hbue.ordering.ai.security.AiSecurityErrorHandler;
import com.hbue.ordering.common.redis.RedisOperationsService;
import com.hbue.ordering.common.web.security.JwtUserIdentity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ResourceLoader;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;

import java.io.IOException;
import java.io.InputStream;
import java.security.interfaces.RSAPublicKey;
import java.util.Objects;

/**
 * AI 服务的无状态 JWT 资源服务器配置。
 *
 * <p>与其它业务服务保持一致：使用认证服务的 RSA 公钥校验签名、签发方和有效期，
 * 再检查共享 Redis 中的注销黑名单，并通过 {@link JwtUserIdentity} 把公开用户 UUID
 * 换成内部用户编号、校验登录凭据版本。只有存活探测与接口文档匿名放行，AI 业务
 * 端点一律要求认证；运行指标端点只允许 SYSTEM_ADMIN 读取；默认拒绝未声明的路径，
 * 避免后续新增调试接口时被意外公开。</p>
 *
 * <p>菜单向量同步属于管理侧写接口，需要角色限制：因此启用方法级安全，由
 * Controller 方法上的 {@code @PreAuthorize} 限制 SYSTEM_ADMIN / GENERAL_MANAGER；
 * 普通检索与对话仍只要求已认证。安全过滤链先完成身份认证，方法级权限在进入
 * Controller 前再校验，角色不足由统一访问拒绝处理器返回 403。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Configuration
@EnableMethodSecurity
public class AiSecurityConfig {

    /**
     * 创建安全过滤链。
     *
     * @param http         Spring Security 配置入口
     * @param errorHandler 统一安全错误响应处理器
     * @return 无状态安全过滤链
     * @throws Exception 过滤链无法构建时抛出
     */
    @Bean
    public SecurityFilterChain aiSecurityFilterChain(HttpSecurity http,
                                                     AiSecurityErrorHandler errorHandler,
                                                     @Value("${security.jwt.allow-uri-query-token:false}")
                                                     boolean allowUriQueryToken) throws Exception {
        http
                // 使用 Authorization Bearer 凭据，不依赖 Cookie 或服务端会话。
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(errorHandler)
                        .accessDeniedHandler(errorHandler))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        // 指标端点暴露 token 消耗、配额拒绝与调用量等运行数据，只允许系统管理员读取，
                        // 避免任意已认证用户借此推断平台调用规模；监控抓取可使用管理员令牌。
                        .requestMatchers("/actuator/metrics", "/actuator/metrics/**").hasRole("SYSTEM_ADMIN")
                        // 存活探测不访问业务数据，允许匿名用于本地与容器健康检查。
                        .requestMatchers("/ai/ping").permitAll()
                        // 内部服务间接口不在网关路由内，统一由控制器校验 X-Internal-Token，
                        // 与 notification-service、support-service 的内部接口口径一致。
                        .requestMatchers("/internal/**").permitAll()
                        // 对话入口需要已验证身份：用户 ID 只能从 JWT 中取得，不接受请求体传入。
                        .requestMatchers("/ai", "/ai/**").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(oauth -> oauth
                        // 仅在显式开启时支持 GET 请求通过 access_token 查询参数携带令牌，
                        // 供浏览器地址栏直接访问向量调试接口；POST 仍只认 Authorization 头。
                        .bearerTokenResolver(aiBearerTokenResolver(allowUriQueryToken))
                        // 令牌无效或未提供时也使用项目统一响应体，而不是默认空响应。
                        .authenticationEntryPoint(errorHandler)
                        .accessDeniedHandler(errorHandler)
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter())));
        return http.build();
    }

    /**
     * 构建 AI 服务使用的 Bearer 令牌解析器。
     *
     * <p>默认行为与其它服务一致，只从 {@code Authorization: Bearer} 头读取令牌。
     * 当 {@code security.jwt.allow-uri-query-token=true} 时允许 GET 请求额外从
     * {@code access_token} 查询参数读取令牌：浏览器地址栏无法自定义请求头，这是
     * 为了在本地直接粘贴 URL 调试向量检索/入库接口而增加的有限便利。
     * {@link DefaultBearerTokenResolver} 本身只在 GET 请求上读取查询参数，非 GET
     * 写操作仍必须携带 Authorization 头。查询参数会进入浏览器历史和访问日志，
     * 生产环境应保持关闭（默认 false）。</p>
     *
     * @param allowUriQueryToken 是否允许 GET 请求通过 access_token 查询参数携带令牌
     * @return Bearer 令牌解析器
     */
    private BearerTokenResolver aiBearerTokenResolver(boolean allowUriQueryToken) {
        DefaultBearerTokenResolver resolver = new DefaultBearerTokenResolver();
        resolver.setAllowUriQueryParameter(allowUriQueryToken);
        return resolver;
    }

    /**
     * 将 JWT 的 roles 声明转换为 Spring Security 角色集合。
     *
     * @return 角色认证转换器
     */
    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("roles");
        authorities.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }

    /**
     * 创建包含黑名单与身份版本检查的 JWT 解码器。
     *
     * <p>公钥在启动时读取，缺失即启动失败；令牌缺少 jti 或 Redis 状态无法确认时
     * 一律拒绝认证，避免依赖故障被解释为已注销或未注销。验签通过后再回查身份服务，
     * 得到内部用户编号作为后续配额与调用日志的主体。</p>
     *
     * @param resourceLoader         公钥资源加载器
     * @param publicKeyLocation      X.509 PEM 公钥地址
     * @param issuer                 可信 JWT 签发方
     * @param redisOperationsService 共享 Redis 操作组件
     * @param blacklistKeyPrefix     与注销服务一致的黑名单 Key 前缀
     * @param userIdentity           公开身份转内部身份的解析组件
     * @return JWT 解码器
     */
    @Bean
    public JwtDecoder aiJwtDecoder(ResourceLoader resourceLoader,
                                   @Value("${security.jwt.public-key-location}") String publicKeyLocation,
                                   @Value("${security.jwt.issuer}") String issuer,
                                   RedisOperationsService redisOperationsService,
                                   @Value("${security.jwt.blacklist-key-prefix:auth:access-token:blacklist:}")
                                   String blacklistKeyPrefix,
                                   JwtUserIdentity userIdentity) {
        try (InputStream input = resourceLoader.getResource(publicKeyLocation).getInputStream()) {
            RSAPublicKey publicKey = Objects.requireNonNull(
                    RsaKeyConverters.x509().convert(input), "RSA 公钥不能为空");
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(publicKey).build();
            decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
            // 验签通过后再检查 jti 黑名单，最后换成内部用户编号主体。
            return token -> userIdentity.toInternalPrincipal(
                    decodeAndCheckBlacklist(decoder, token, redisOperationsService, blacklistKeyPrefix));
        } catch (IOException exception) {
            throw new IllegalStateException("读取 AI 服务 JWT RSA 公钥失败", exception);
        }
    }

    /**
     * 先验证令牌真实性，再按 jti 校验注销状态。
     *
     * @param decoder                已配置 RSA 与签发方校验的解码器
     * @param token                  客户端提交的 Bearer Token
     * @param redisOperationsService 共享 Redis 操作组件
     * @param blacklistKeyPrefix     黑名单 Key 前缀
     * @return 已通过全部校验的 JWT
     * @throws JwtException 令牌无效、已注销或 Redis 无法确认状态时抛出
     */
    private Jwt decodeAndCheckBlacklist(JwtDecoder decoder, String token,
                                        RedisOperationsService redisOperationsService,
                                        String blacklistKeyPrefix) {
        Jwt jwt = decoder.decode(token);
        if (jwt.getId() == null || jwt.getId().isBlank()) {
            throw new JwtException("访问令牌缺少 jti 声明");
        }
        try {
            // 只有 Redis 明确返回 false 才接受令牌；故障或未知结果均拒绝认证。
            Boolean blacklisted = redisOperationsService.hasKey(blacklistKeyPrefix + jwt.getId());
            if (!Boolean.FALSE.equals(blacklisted)) {
                throw new JwtException("访问令牌已注销或状态无法确认");
            }
        } catch (JwtException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new JwtException("无法校验访问令牌黑名单", exception);
        }
        return jwt;
    }
}
