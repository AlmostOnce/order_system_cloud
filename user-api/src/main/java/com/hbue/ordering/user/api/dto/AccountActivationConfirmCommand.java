package com.hbue.ordering.user.api.dto;

/**
 * 邀请账号激活：使用一次性凭据设置登录密码的命令。
 *
 * <p>凭据由校验步骤签发，5 分钟内一次性消费；密码只用于写入用户服务，
 * 任何日志、异常或 toString 都不得暴露原文。</p>
 *
 * @param token       一次性激活凭据（64 位小写十六进制）
 * @param newPassword 被邀请人设置的登录密码
 */
public record AccountActivationConfirmCommand(String token, String newPassword) {
    @Override
    public String toString() {
        return "AccountActivationConfirmCommand[redacted]";
    }
}
