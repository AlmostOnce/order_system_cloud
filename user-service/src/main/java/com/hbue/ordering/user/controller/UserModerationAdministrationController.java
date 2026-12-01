package com.hbue.ordering.user.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.user.service.UserService;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 账号处置接口（台账 B4）。
 *
 * <p>当前提供一键重置违规头像（封内容 + 删文件 + 清列）。</p>
 *
 * <p>为什么重置不暴露成文件域的管理接口：封内容是平台级内容处置，统一由持有处置
 * 语义的业务服务（用户服务的头像重置）发起内部调用，管理端页面只面对「账号」这一
 * 个对象，不直接操作文件域。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@Validated
@RestController
@Tag(name = "账号处置")
@RequestMapping("/users")
@PreAuthorize("hasRole('SYSTEM_ADMIN')")
public class UserModerationAdministrationController {

    /**
     * 用户业务服务。
     */
    private final UserService userService;

    /**
     * 创建账号处置接口。
     *
     * @param userService 用户业务服务
     */
    public UserModerationAdministrationController(UserService userService) {
        this.userService = userService;
    }

    /**
     * 一键重置指定账号的违规头像。
     *
     * @param jwt      当前登录操作者 JWT
     * @param userUuid 目标用户对外标识
     * @return 无数据的成功响应
     * @throws com.hbue.ordering.common.core.exception.BusinessException 目标标识格式错误、目标不存在、未设置自定义头像或文件服务不可用时由统一异常处理转换为响应
     */
    @PostMapping("/{userUuid}/avatar/reset")
    public ApiResponse<Void> resetAvatar(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("userUuid") String userUuid
    ) {
        Long userId = userService.resolvePublicUserId(userUuid);
        userService.resetUserAvatar(operatorId(jwt), userId);
        return ApiResponse.success(null);
    }

    /**
     * 从已通过资源服务器校验的 JWT 中取出当前操作者 ID。
     *
     * @param jwt 当前登录操作者 JWT
     * @return 操作者用户 ID
     */
    private Long operatorId(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());
    }
}
