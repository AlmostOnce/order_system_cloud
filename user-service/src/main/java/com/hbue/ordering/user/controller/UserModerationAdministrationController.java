package com.hbue.ordering.user.controller;
import com.hbue.ordering.common.web.audit.AuditCoverageExempt;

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
 * 账号处置接口（台账 B4/B5）。
 *
 * <p>当前提供一键重置违规头像（封内容 + 删文件 + 清列）与一键重置违规昵称
 * （原名挂 16 位标记 + 黑名单收录 + 令牌作废 + 升级制量刑）。</p>
 *
 * <p>为什么重置不暴露成文件域的管理接口：封内容是平台级内容处置，统一由持有处置
 * 语义的业务服务（用户服务的头像重置）发起内部调用，管理端页面只面对「账号」这一
 * 个对象，不直接操作文件域。昵称处置同理收口在用户服务：改名、踢人、收词库
 * 三步必须同事务，拆到别的服务会出现半完成状态。</p>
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
    @AuditCoverageExempt("UserServiceImpl 已记 USER_AVATAR_RESET")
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
     * 一键重置指定账号的违规昵称（台账 B5）。
     *
     * <p>缺省生成「原名#16位标记」，可传 {@code replacement} 指定新昵称。处置同时
     * 把原昵称收进黑名单、作废目标账号全部令牌（所有端需重新登录），并按 NICKNAME
     * 类型走处罚升级制。响应体供管理端回显新昵称与量刑结果。</p>
     *
     * @param jwt      当前登录操作者 JWT
     * @param userUuid 目标用户对外标识
     * @param request  处置参数，{@code replacement} 可为空
     * @return 处置结果：新昵称、原名是否已进黑名单、实际处罚
     * @throws com.hbue.ordering.common.core.exception.BusinessException 目标标识格式错误、目标不存在、
     *         指定名长度非法、昵称生成冲突或并发处置冲突时由统一异常处理转换为响应
     */
    @AuditCoverageExempt("UserServiceImpl 已记 USER_NICKNAME_RESET")
    @PostMapping("/{userUuid}/nickname/reset")
    public ApiResponse<com.hbue.ordering.user.vo.NicknameResetVO> resetNickname(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("userUuid") String userUuid,
            @org.springframework.web.bind.annotation.RequestBody(required = false)
            com.hbue.ordering.user.dto.request.NicknameResetRequest request
    ) {
        Long userId = userService.resolvePublicUserId(userUuid);
        String replacement = request == null ? null : request.replacement();
        return ApiResponse.success(userService.resetNickname(operatorId(jwt), userId, replacement));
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
