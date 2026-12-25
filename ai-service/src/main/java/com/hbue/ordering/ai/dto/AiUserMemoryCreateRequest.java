package com.hbue.ordering.ai.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 写入长期偏好记忆请求（用户侧显式表达或确认）。
 *
 * <p>请求体只包含记忆正文：用户编号由服务端从已验签 JWT 解析，来源由接口路径决定
 * （直接写入为 USER_STATEMENT，助手追问后的确认写入为 BUSINESS_CONFIRMED），
 * 客户端不能指定 userId、memoryType 或 source，避免伪造来源绕过白名单。</p>
 *
 * @param content 记忆正文，业务上限 120 字，由服务层按码点做最终校验与敏感信息/投毒拦截
 * @author order-system
 * @date 2026-12-25
 */
public record AiUserMemoryCreateRequest(
        @NotBlank(message = "记忆内容不能为空")
        @Size(max = 240, message = "记忆内容过长")
        String content) {
}
