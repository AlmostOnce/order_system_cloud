package com.hbue.ordering.user.vo;

/**
 * 管理端开通邀请账号的结果。
 *
 * <p>只回显管理员本次提交的用户名、角色与邮箱，以及可直接复制转交的开通链接；
 * 不返回内部主键、密码或任何可用凭据（链接凭据本身已包含一次性令牌）。
 * 链接不发送邮件，由管理员线下交给被邀请人；链接生成失败时为 null，
 * 账号仍然已创建，可通过重发接口重新生成。</p>
 *
 * @param userUuid   对外用户标识
 * @param userNo     永久用户号
 * @param username   用户名
 * @param roleCode   角色编码
 * @param email      账号邮箱（已规范化）
 * @param inviteLink 一次性开通链接；生成失败时为 null
 */
public record AdminAccountCreateResultVO(
        String userUuid,
        String userNo,
        String username,
        String roleCode,
        String email,
        String inviteLink
) {
}
