package com.hbue.ordering.user.vo;

/**
 * 管理端批量账号摘要视图。
 *
 * <p>供图片黑名单等管理页面把「上传者/操作者用户 ID」解析成可读姓名使用。
 * 只返回定位与展示所需的最少字段：内部主键用于与调用方回传的 ID 对齐，用户名与
 * 角色用于辨认，删除时间用于说明「账号已注销」。不返回邮箱、手机号、密码等字段，
 * 调用方也没有按此接口扩大账号检索范围的能力。</p>
 *
 * @param userId    内部用户主键，仅用于与调用方持有的 ID 对齐
 * @param userUuid  对外稳定标识
 * @param userNo    永久用户号
 * @param username  用户名；注销后由服务端匿名化，可能已不是原姓名
 * @param roleCode  当前角色编码
 * @param status    账号状态：1 启用，0 封禁
 * @param deleted   是否已注销（deleted_at 非空）
 * @author order-system
 * @date 2026-12-04
 */
public record UserAccountBriefVO(
        Long userId,
        String userUuid,
        String userNo,
        String username,
        String roleCode,
        Integer status,
        boolean deleted
) {
}
