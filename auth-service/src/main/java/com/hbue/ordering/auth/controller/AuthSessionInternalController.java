package com.hbue.ordering.auth.controller;

import com.hbue.ordering.auth.service.RefreshTokenService;
import com.hbue.ordering.auth.vo.ActiveSessionVO;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 活动会话查询与单设备下线，仅服务间调用。
 *
 * <p>认证服务持有 Refresh Token，用户服务持有 userUuid → userId 的解析能力，
 * 因此管理端接口放在用户服务，这里只提供内部能力。用共享密钥而不是 JWT 鉴权：
 * 调用方是服务本身，没有终端用户身份；用户服务侧再校验 SYSTEM_ADMIN。</p>
 *
 * <p>不返回 Refresh Token，只返回随机 sessionId；真实令牌由服务端反查。
 * 全量下线仍走用户服务的 {@code credential_version} 递增，两套机制互不替代。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@RestController
@RequestMapping("/internal/auth/sessions")
public class AuthSessionInternalController {

    private final RefreshTokenService refreshTokenService;
    private final InternalScopeTokenVerifier tokens;

    /**
     * 创建内部会话接口。
     *
     * @param refreshTokenService 令牌服务
     * @param tokens              内部共享密钥校验器
     */
    public AuthSessionInternalController(
            RefreshTokenService refreshTokenService,
            InternalScopeTokenVerifier tokens
    ) {
        this.refreshTokenService = refreshTokenService;
        this.tokens = tokens;
    }

    /**
     * 列出指定用户的活动会话。
     *
     * @param userId 用户 ID
     * @param token  内部共享密钥
     * @return 会话列表
     */
    @GetMapping
    public ApiResponse<List<ActiveSessionVO>> list(
            @RequestParam("userId") Long userId,
            @RequestHeader(value = "X-Internal-Token", required = false) String token
    ) {
        tokens.verify(token);
        return ApiResponse.success(refreshTokenService.listSessions(userId));
    }

    /**
     * 下线指定用户的一台设备。
     *
     * @param userId    用户 ID，用于归属校验
     * @param sessionId 会话 ID
     * @param token     内部共享密钥
     * @return 是否命中并下线
     */
    @DeleteMapping("/{sessionId}")
    public ApiResponse<Boolean> revoke(
            @PathVariable("sessionId") String sessionId,
            @RequestParam("userId") Long userId,
            @RequestHeader(value = "X-Internal-Token", required = false) String token
    ) {
        tokens.verify(token);
        return ApiResponse.success(refreshTokenService.revokeSession(userId, sessionId));
    }
}
