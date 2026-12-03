package com.hbue.ordering.user.client;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.user.vo.UserSessionVO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * 认证服务的活动会话客户端。
 *
 * <p>会话凭据保存在 auth-service 的 Redis 中，用户服务不直接访问那份数据；
 * 只通过内部接口查询与单设备下线。管理端的 userUuid → userId 解析留在用户服务，
 * 因此认证服务不需要知道对外标识。</p>
 *
 * <p>响应里不会有 Refresh Token，只有不可反推的 sessionId。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@FeignClient(name = "auth-service", contextId = "authSessionClient")
public interface AuthSessionClient {

    /**
     * 查询用户活动会话。
     *
     * @param internalToken 服务间共享密钥
     * @param userId        用户 ID
     * @return 会话列表
     */
    @GetMapping("/internal/auth/sessions")
    ApiResponse<List<UserSessionVO>> listSessions(
            @RequestHeader("X-Internal-Token") String internalToken,
            @RequestParam("userId") Long userId
    );

    /**
     * 下线一台设备。
     *
     * @param internalToken 服务间共享密钥
     * @param userId        用户 ID，用于归属校验
     * @param sessionId     会话 ID
     * @return 是否命中并下线
     */
    @DeleteMapping("/internal/auth/sessions/{sessionId}")
    ApiResponse<Boolean> revokeSession(
            @RequestHeader("X-Internal-Token") String internalToken,
            @RequestParam("userId") Long userId,
            @PathVariable("sessionId") String sessionId
    );
}
