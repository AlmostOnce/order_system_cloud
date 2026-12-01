package com.hbue.ordering.audit.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.response.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 把审计服务的未登录与角色拒绝响应保持为项目统一 {@link ApiResponse} JSON。
 *
 * <p>安全错误发生在 MVC 之外，全局异常处理器接不到，因此必须在这里单独写出，
 * 否则前端拿到的是 Spring 默认的 HTML 错误页，无法按统一错误码处理。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@Component
public class AuditSecurityErrorHandler implements AuthenticationEntryPoint, AccessDeniedHandler {

    /**
     * 项目统一 JSON 编码器。
     */
    private final ObjectMapper json;

    /**
     * 注入项目统一 JSON 编码器，避免安全错误走 Spring 默认 HTML 响应。
     *
     * @param json JSON 编码器
     */
    public AuditSecurityErrorHandler(ObjectMapper json) {
        this.json = json;
    }

    /**
     * 未通过 JWT 校验（含黑名单校验失败）时返回统一 401，不把校验细节写入响应。
     *
     * @param request   请求
     * @param response  响应
     * @param exception 认证异常
     * @throws IOException 写出失败
     */
    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException exception) throws IOException {
        write(response, HttpServletResponse.SC_UNAUTHORIZED, CommonErrorCode.UNAUTHORIZED);
    }

    /**
     * 令牌有效但不是系统管理员时返回统一 403。
     *
     * @param request   请求
     * @param response  响应
     * @param exception 授权异常
     * @throws IOException 写出失败
     */
    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException exception) throws IOException {
        write(response, HttpServletResponse.SC_FORBIDDEN, CommonErrorCode.FORBIDDEN);
    }

    /**
     * 以 UTF-8 写出不含内部异常信息的统一错误包络。
     *
     * @param response 响应
     * @param status   HTTP 状态码
     * @param code     业务错误码
     * @throws IOException 写出失败
     */
    private void write(HttpServletResponse response, int status, CommonErrorCode code) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        json.writeValue(response.getWriter(), ApiResponse.failure(code));
    }
}
