package com.hbue.ordering.user.api.vo;

/**
 * 邀请账号激活凭据。
 *
 * <p>邮箱验证码校验通过后签发，只用于下一步设置密码。凭据一次性消费且
 * 短时有效，不接受续期；前端只保存内存，不写入本地存储。</p>
 *
 * @param token     一次性激活凭据（64 位小写十六进制）
 * @param expiresIn 有效期（秒）
 */
public record AccountActivationGrantVO(String token, int expiresIn) {
    @Override
    public String toString() {
        return "AccountActivationGrantVO[redacted]";
    }
}
