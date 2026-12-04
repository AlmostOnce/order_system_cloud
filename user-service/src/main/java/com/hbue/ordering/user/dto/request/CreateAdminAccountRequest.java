package com.hbue.ordering.user.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 管理端开通运营账号的请求。
 *
 * <p>只允许指定用户名、邮箱与角色：密码不由管理员设定，被邀请人通过邮箱
 * 验证码激活时自行设置；数据范围也不在这里授予，仍由业务管理角色单独操作。</p>
 *
 * @param username 用户名（展示昵称），2–64 个字符
 * @param email    被邀请人邮箱，用于接收激活验证码
 * @param roleCode 目标角色编码，只接受运营角色，不接受 CUSTOMER
 */
public record CreateAdminAccountRequest(
        @NotBlank(message = "用户名不能为空")
        @Size(max = 64, message = "用户名不能超过 64 个字符")
        String username,

        @NotBlank(message = "邮箱不能为空")
        @Size(max = 254, message = "邮箱不能超过 254 个字符")
        String email,

        @NotBlank(message = "角色不能为空")
        @Size(max = 32, message = "角色编码不合法")
        String roleCode
) {
}
