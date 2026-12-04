package com.hbue.ordering.auth.controller;

import com.hbue.ordering.auth.service.AccountActivationService;
import com.hbue.ordering.auth.util.ClientIpResolver;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.user.api.dto.AccountActivationConfirmCommand;
import com.hbue.ordering.user.api.dto.AccountActivationVerifyCommand;
import com.hbue.ordering.user.api.vo.AccountActivationGrantVO;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 邀请账号激活的匿名接口。
 *
 * <p>被邀请人在登录页未登录状态下使用：先校验邮箱验证码，再用一次性凭据设置密码。
 * 两个路径都必须在网关与认证服务安全配置中放行；发送验证码由管理端开通动作触发，
 * 不在这里提供匿名重发入口，避免把接口变成邮件轰炸通道。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@RestController
@RequestMapping("/auth/account-activation")
public class AccountActivationController {

    private final AccountActivationService activation;

    public AccountActivationController(AccountActivationService activation) {
        this.activation = activation;
    }

    /**
     * 校验邮箱验证码并换取一次性激活凭据。
     *
     * @param body    邮箱与 6 位验证码
     * @param request 当前请求，用于提取来源 IP 限流
     * @return 一次性凭据与有效期
     */
    @PostMapping("/verify")
    public ApiResponse<AccountActivationGrantVO> verify(
            @RequestBody AccountActivationVerifyCommand body,
            HttpServletRequest request) {
        return ApiResponse.success(
                activation.verify(body, ClientIpResolver.resolve(request))
        );
    }

    /**
     * 使用一次性凭据设置登录密码并完成激活。
     *
     * @param body    一次性凭据与新密码
     * @param request 当前请求，用于提取来源 IP 限流
     */
    @PostMapping("/confirm")
    public ApiResponse<Void> confirm(
            @RequestBody AccountActivationConfirmCommand body,
            HttpServletRequest request) {
        activation.confirm(body, ClientIpResolver.resolve(request));
        return ApiResponse.success(null);
    }
}
