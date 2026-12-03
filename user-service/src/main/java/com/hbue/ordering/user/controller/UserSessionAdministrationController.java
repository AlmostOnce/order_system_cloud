package com.hbue.ordering.user.controller;
import com.hbue.ordering.common.web.audit.AuditCoverageExempt;
import com.hbue.ordering.common.web.audit.Audited;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.user.client.AuthSessionClient;
import com.hbue.ordering.user.service.UserService;
import com.hbue.ordering.user.vo.UserSessionVO;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 账号会话治理接口。
 *
 * <p>提供两级下线能力：</p>
 * <ul>
 *   <li>全量下线：递增 {@code credential_version}，目标账号所有设备下次请求 401；</li>
 *   <li>单设备下线：删除认证服务里那一个 Refresh Token，其它设备不受影响。</li>
 * </ul>
 *
 * <p>为什么不复用启停接口：停用阻止的是下一次登录，且会让账号进入"禁用"状态，
 * 需要人工再启用；而"怀疑令牌泄露""在公共设备忘了退出"只想终止已登录的会话，
 * 不该顺手改账号状态。也不复用改角色接口：那会真的改动身份，副作用更大。</p>
 *
 * <p>全量下线刻意不另建失效逻辑——它完全复用既有的 {@code credential_version}；
 * 单设备下线走 Refresh Token 删除，这是会话本身的自然粒度，不触碰账号状态。</p>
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
     * 认证服务的会话客户端。
     */
    private final AuthSessionClient authSessionClient;

    /**
     * 服务间共享密钥。
     */
    private final String internalScopeToken;

    /**
     * 创建账号会话治理接口。
     *
     * @param userService        用户业务服务
     * @param authSessionClient  认证服务会话客户端
     * @param internalScopeToken 服务间共享密钥
     */
    public UserSessionAdministrationController(
            UserService userService,
            AuthSessionClient authSessionClient,
            @Value("${internal.scope.token:}") String internalScopeToken
    ) {
        this.userService = userService;
        this.authSessionClient = authSessionClient;
        this.internalScopeToken = internalScopeToken;
    }

    /**
     * 查询指定账号当前仍有效的会话。
     *
     * <p>响应中不含 Refresh Token，只有不可反推的 sessionId。这是只读查询，
     * 不进审计——会话列表会随刷新变化，逐次留痕只会淹没真正改变状态的动作。</p>
     *
     * @param userUuid 目标用户对外标识
     * @return 会话列表，最近活动在前
     */
    @GetMapping("/{userUuid}/sessions")
    public ApiResponse<List<UserSessionVO>> listSessions(@PathVariable("userUuid") String userUuid) {
        Long userId = userService.resolvePublicUserId(userUuid);
        ApiResponse<List<UserSessionVO>> response =
                authSessionClient.listSessions(internalScopeToken, userId);
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "认证服务暂时不可用，请稍后重试");
        }
        return ApiResponse.success(response.getData() == null ? List.of() : response.getData());
    }

    /**
     * 下线指定账号的某一台设备。
     *
     * @param jwt       当前登录操作者 JWT
     * @param userUuid  目标用户对外标识
     * @param sessionId 会话标识
     * @return 是否命中并下线；未命中时返回 false，由管理端提示刷新列表
     */
    @Audited(action = "USER_SESSION_REVOKE_DEVICE", targetType = "USER",
            targetId = "#userUuid", snapshot = false)
    @DeleteMapping("/{userUuid}/sessions/{sessionId}")
    public ApiResponse<Boolean> revokeSession(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("userUuid") String userUuid,
            @PathVariable("sessionId") String sessionId
    ) {
        Long userId = userService.resolvePublicUserId(userUuid);
        // 与强制下线同一条硬约束：处置不能发生在操作者自己身上，前端置灰只是第一道门。
        if (operatorId(jwt).equals(userId)) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN,
                    "不能对本人执行会话下线，请使用退出登录");
        }
        ApiResponse<Boolean> response =
                authSessionClient.revokeSession(internalScopeToken, userId, sessionId);
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "认证服务暂时不可用，请稍后重试");
        }
        return ApiResponse.success(Boolean.TRUE.equals(response.getData()));
    }

    /**
     * 强制指定账号下线（全部设备）。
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
     * @param jwt 当前已登录操作者 JWT
     * @return 操作者用户 ID
     */
    private Long operatorId(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());
    }
}
