package com.hbue.ordering.user.api.client;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.user.api.dto.AccountActivationConfirmCommand;
import com.hbue.ordering.user.api.dto.AccountActivationVerifyCommand;
import com.hbue.ordering.user.api.vo.AccountActivationGrantVO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * 邀请账号激活的用户服务内部客户端。
 *
 * <p>只供 auth-service 在登录前调用，携带服务间共享令牌；不直接暴露给终端。
 * 校验与确认都走用户服务，认证服务本身不保存验证码、凭据或密码。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@FeignClient(
        name = "user-service",
        contextId = "accountActivation",
        configuration = UserServiceInternalConfiguration.class
)
public interface AccountActivationClient {

    /**
     * 校验邮箱验证码并换取一次性激活凭据。
     *
     * @param body 邮箱与 6 位验证码
     * @return 一次性激活凭据与有效期
     */
    @PostMapping("/internal/users/account-activation/verify")
    ApiResponse<AccountActivationGrantVO> verify(@RequestBody AccountActivationVerifyCommand body);

    /**
     * 使用一次性凭据设置登录密码并标记邮箱已验证。
     *
     * @param body 一次性凭据与新密码
     */
    @PostMapping("/internal/users/account-activation/confirm")
    ApiResponse<Void> confirm(@RequestBody AccountActivationConfirmCommand body);
}
