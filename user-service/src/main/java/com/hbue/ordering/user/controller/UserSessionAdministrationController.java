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
 * 账号会话治理接口。
 *
 * <p>只提供一件事：把指定账号已签发的令牌全部作废。实现上只递增
 * {@code credential_version}，不动 {@code status} 与 {@code role_code}，
 * 因此目标账号重新登录后立刻恢复正常。</p>
 *
 * <p>为什么不复用启停接口：停用阻止的是下一次登录，且会让账号进入"禁用"状态，
 * 需要人工再启用；而"怀疑令牌泄露""在公共设备忘了退出"只想终止已登录的会话，
 * 不该顺手改账号状态。也不复用改角色接口：那会真的改动身份，副作用更大。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@Validated
@RestController
@Tag(name = "会话治理")
@RequestMapping("/users")
@PreAuthorize("hasRole('SYSTEM_ADMIN')")
public class UserSessionAdministrationController {

    /**
     * 用户业务服务。
     */
    private final UserService userService;

    /**
     * 创建账号会话治理接口。
     *
     * @param userService 用户业务服务
     */
    public UserSessionAdministrationController(UserService userService) {
        this.userService = userService;
    }

    /**
     * 强制指定账号下线。
     *
     * @param jwt      当前登录操作者 JWT
     * @param userUuid 目标用户对外标识
     * @return 无数据的成功响应
     * @throws com.hbue.ordering.common.core.exception.BusinessException 目标标识格式错误、目标账号不存在时由统一异常处理转换为响应
     */
    @AuditCoverageExempt("UserServiceImpl 已记 USER_SESSION_REVOKE")
    @PostMapping("/{userUuid}/sessions/revoke")
    public ApiResponse<Void> revokeSessions(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("userUuid") String userUuid
    ) {
        Long userId = userService.resolvePublicUserId(userUuid);
        // 操作者身份取自已验签 JWT；是否允许操作该目标由 Service 再校验。
        userService.revokeUserSessions(operatorId(jwt), userId);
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
