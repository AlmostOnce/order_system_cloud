package com.hbue.ordering.auth.service;

import com.hbue.ordering.user.api.dto.AccountActivationConfirmCommand;
import com.hbue.ordering.user.api.dto.AccountActivationVerifyCommand;
import com.hbue.ordering.user.api.vo.AccountActivationGrantVO;

/**
 * 邀请账号激活的登录前流程。
 *
 * <p>认证服务只做两件事：按来源 IP 限流、把请求转给用户服务；
 * 验证码、一次性凭据与密码校验的权威都在用户服务。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
public interface AccountActivationService {

    /**
     * 校验邮箱验证码并换取一次性激活凭据。
     *
     * @param body   邮箱与 6 位验证码
     * @param source 来源标识（IP），用于限流
     * @return 一次性凭据与有效期
     */
    AccountActivationGrantVO verify(AccountActivationVerifyCommand body, String source);

    /**
     * 使用一次性凭据设置登录密码并完成激活。
     *
     * @param body   一次性凭据与新密码
     * @param source 来源标识（IP），用于限流
     */
    void confirm(AccountActivationConfirmCommand body, String source);
}
