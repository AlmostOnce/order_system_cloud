package com.hbue.ordering.user.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import com.hbue.ordering.user.api.dto.AccountActivationConfirmCommand;
import com.hbue.ordering.user.api.dto.AccountActivationVerifyCommand;
import com.hbue.ordering.user.api.vo.AccountActivationGrantVO;
import com.hbue.ordering.user.service.AccountActivationService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 邀请账号激活的内部接口。
 *
 * <p>调用方只有 auth-service：登录页在未登录状态发起激活，由认证服务统一限流后
 * 携带 {@code X-Internal-Token} 转到本服务。接口本身没有角色门禁，安全性由
 * 服务间令牌、验证码与一次性凭据共同保证；绝不能直接暴露给浏览器。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@RestController
@RequestMapping("/internal/users/account-activation")
public class AccountActivationInternalController {

    private final InternalScopeTokenVerifier credentials;
    private final AccountActivationService activation;

    public AccountActivationInternalController(InternalScopeTokenVerifier credentials,
                                               AccountActivationService activation) {
        this.credentials = credentials;
        this.activation = activation;
    }

    /**
     * 校验邮箱验证码并签发一次性激活凭据。
     *
     * @param token 服务间共享令牌
     * @param body  邮箱与 6 位验证码
     * @return 一次性凭据与有效期
     */
    @PostMapping("/verify")
    public ApiResponse<AccountActivationGrantVO> verify(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestBody AccountActivationVerifyCommand body) {
        credentials.verify(token);
        return ApiResponse.success(activation.verify(body.email(), body.code()));
    }

    /**
     * 使用一次性凭据设置登录密码并完成激活。
     *
     * @param token 服务间共享令牌
     * @param body  一次性凭据与新密码
     */
    @PostMapping("/confirm")
    public ApiResponse<Void> confirm(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestBody AccountActivationConfirmCommand body) {
        credentials.verify(token);
        activation.confirm(body.token(), body.newPassword());
        return ApiResponse.success(null);
    }
}
