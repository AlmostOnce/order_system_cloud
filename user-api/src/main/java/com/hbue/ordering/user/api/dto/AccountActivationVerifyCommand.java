package com.hbue.ordering.user.api.dto;

/**
 * 邀请账号激活：校验邮箱验证码的命令。
 *
 * <p>认证服务在登录前把用户填写的邮箱与验证码转给用户服务，用户服务
 * 校验验证码并签发一次性激活凭据。邮箱与验证码都属于凭据材料，禁止
 * 通过日志或异常消息回显。</p>
 *
 * @param email 被邀请账号的邮箱
 * @param code  6 位数字验证码
 */
public record AccountActivationVerifyCommand(String email, String code) {
    @Override
    public String toString() {
        return "AccountActivationVerifyCommand[redacted]";
    }
}
