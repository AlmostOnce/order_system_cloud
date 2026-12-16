package com.hbue.ordering.auth.service.impl;

import com.hbue.ordering.auth.dto.request.LoginRequest;
import com.hbue.ordering.auth.dto.request.RefreshTokenRequest;
import com.hbue.ordering.auth.model.RefreshTokenInfo;
import com.hbue.ordering.auth.service.*;
import com.hbue.ordering.auth.vo.LoginVO;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.user.api.client.UserServiceClient;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 认证业务服务测试。
 *
 * @author order-system
 * @date 2026-09-23
 */
class AuthServiceImplTest {

    /**
     * 验证用户服务返回认证失败时，认证服务向调用方返回未授权异常。
     */
    @Test
    void shouldReturnUnauthorizedWhenUserServiceRejectsCredentials() {
        UserServiceClient userServiceClient = mock(UserServiceClient.class);
        when(userServiceClient.authenticate(any())).thenReturn(
                ApiResponse.failure(
                        CommonErrorCode.UNAUTHORIZED,
                        "用户名或密码错误"
                )
        );

        AuthServiceImpl authService = createAuthService(userServiceClient);
        LoginRequest request = new LoginRequest();
        request.setAccount("test-user");
        request.setPassword("wrong-password");

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> authService.login(request)
        );

        assertEquals(
                CommonErrorCode.UNAUTHORIZED,
                exception.getErrorCode()
        );
    }

    /**
     * 验证同一账号连续达到失败阈值后，登录请求改为返回频率限制错误。
     */
    @Test
    void shouldReturnTooManyRequestsAfterRepeatedLoginFailures() {
        UserServiceClient userServiceClient = mock(UserServiceClient.class);
        LoginAttemptService loginAttemptService =
                mock(LoginAttemptService.class);
        when(userServiceClient.authenticate(any())).thenReturn(
                ApiResponse.failure(
                        CommonErrorCode.UNAUTHORIZED,
                        "用户名或密码错误"
                )
        );
        when(loginAttemptService.isLocked("test-user"))
                .thenReturn(false, false, false, false, false);
        when(loginAttemptService.recordFailure("test-user"))
                .thenReturn(false, false, false, false, true);

        AuthServiceImpl authService = createAuthService(
                userServiceClient,
                loginAttemptService
        );
        LoginRequest request = new LoginRequest();
        request.setAccount("test-user");
        request.setPassword("wrong-password");

        // 连续提交五次错误凭据，前四次仍按普通认证失败处理。
        for (int attempt = 1; attempt <= 5; attempt++) {
            BusinessException exception = assertThrows(
                    BusinessException.class,
                    () -> authService.login(request)
            );

            // 达到失败阈值后应改为频率限制错误，阻止继续尝试密码。
            if (attempt == 5) {
                assertEquals(
                        CommonErrorCode.TOO_MANY_REQUESTS,
                        exception.getErrorCode()
                );
            } else {
                assertEquals(
                        CommonErrorCode.UNAUTHORIZED,
                        exception.getErrorCode()
                );
            }
        }

        // 第五次失败触发账号锁定后，不再向用户服务继续校验密码。
        verify(userServiceClient, org.mockito.Mockito.times(5))
                .authenticate(any());
        verify(loginAttemptService, org.mockito.Mockito.times(5))
                .recordFailure("test-user");
    }

    /**
     * 验证账号已锁定时，登录请求会在调用用户服务前被拒绝。
     */
    @Test
    void shouldRejectLoginBeforeUserServiceWhenAccountIsLocked() {
        UserServiceClient userServiceClient = mock(UserServiceClient.class);
        LoginAttemptService loginAttemptService =
                mock(LoginAttemptService.class);
        when(loginAttemptService.isLocked("test-user")).thenReturn(true);

        AuthServiceImpl authService = createAuthService(
                userServiceClient,
                loginAttemptService
        );
        LoginRequest request = new LoginRequest();
        request.setAccount("test-user");
        request.setPassword("any-password");

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> authService.login(request)
        );

        assertEquals(
                CommonErrorCode.TOO_MANY_REQUESTS,
                exception.getErrorCode()
        );
        verify(userServiceClient, never()).authenticate(any());
        verify(loginAttemptService, never()).recordFailure("test-user");
    }

    /**
     * 验证账号凭据校验成功后会清除历史失败计数和锁定状态。
     */
    @Test
    void shouldClearLoginFailureStateAfterSuccessfulAuthentication() {
        UserServiceClient userServiceClient = mock(UserServiceClient.class);
        LoginAttemptService loginAttemptService =
                mock(LoginAttemptService.class);
        when(loginAttemptService.isLocked("test-user")).thenReturn(false);
        when(userServiceClient.authenticate(any())).thenReturn(
                ApiResponse.success(
                        com.hbue.ordering.user.api.vo.UserBasicVO.builder().emailVerified(true)
                                .userId(5L)
                                .username("test-user")
                                .roleCode("CUSTOMER")
                                .build()
                )
        );

        AuthServiceImpl authService = createAuthService(
                userServiceClient,
                loginAttemptService
        );
        LoginRequest request = new LoginRequest();
        request.setAccount("test-user");
        request.setPassword("correct-password");

        authService.login(request);

        // 登录成功后重置状态，确保后续的失败次数从零开始统计。
        verify(loginAttemptService).recordSuccess("test-user");
    }

    /**
     * 验证用户服务不可用时，认证服务返回服务暂不可用异常。
     */
    @Test
    void shouldReturnServiceUnavailableWhenUserServiceIsUnavailable() {
        UserServiceClient userServiceClient = mock(UserServiceClient.class);
        when(userServiceClient.authenticate(any())).thenReturn(
                ApiResponse.failure(
                        CommonErrorCode.SERVICE_UNAVAILABLE,
                        "用户服务暂时不可用"
                )
        );

        AuthServiceImpl authService = createAuthService(userServiceClient);
        LoginRequest request = new LoginRequest();
        request.setAccount("test-user");
        request.setPassword("test-password");

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> authService.login(request)
        );

        assertEquals(
                CommonErrorCode.SERVICE_UNAVAILABLE,
                exception.getErrorCode()
        );
    }

    /**
     * 验证有效 Refresh Token 能够换取新的访问 Token 和 Refresh Token。
     */
    @Test
    void shouldRefreshTokensAndRotateOldRefreshToken() throws Exception {
        UserServiceClient userServiceClient = mock(UserServiceClient.class);
        JwtTokenService jwtTokenService = mock(JwtTokenService.class);
        RefreshTokenService refreshTokenService =
                mock(RefreshTokenService.class);
        AccessTokenBlacklistService accessTokenBlacklistService =
                mock(AccessTokenBlacklistService.class);
        RedissonClient redissonClient = mock(RedissonClient.class);
        RLock distributedLock = mock(RLock.class);
        String expectedLockKey = "auth:refresh-token:lock:"
                + "66e4f4e9739a9ef9a9d6e414cfd05780c4ab0eb03e21fbf90ebf87e76d4db8f6";

        RefreshTokenInfo refreshTokenInfo = new RefreshTokenInfo(
                5L,
                "测试用户",
                "CUSTOMER"
        );

        when(refreshTokenService.getRefreshTokenInfo("old-refresh-token"))
                .thenReturn(refreshTokenInfo);
        when(userServiceClient.getUserById(5L)).thenReturn(ApiResponse.success(
                com.hbue.ordering.user.api.vo.UserBasicVO.builder().emailVerified(true).userId(5L).userUuid("12345678-1234-4234-8234-123456789abc")
                        .username("测试用户").roleCode("CUSTOMER").build()));
        when(jwtTokenService.createAccessToken(
                "12345678-1234-4234-8234-123456789abc",
                "测试用户",
                "CUSTOMER", 0L
        )).thenReturn("new-access-token");
        // 刷新链路调用的是 7 参重载（凭据版本 + 会话首签时间 + 会话 ID + 设备信息），
        // 打桩签名必须与实现一致，否则 mock 返回 null 导致轮换失败。
        when(refreshTokenService.createRefreshToken(
                eq(5L),
                eq("测试用户"),
                eq("CUSTOMER"), eq(0L), anyLong(),
                org.mockito.ArgumentMatchers.nullable(String.class),
                any()
        )).thenReturn("new-refresh-token");
        when(refreshTokenService.consumeRefreshToken("old-refresh-token"))
                .thenReturn(true);
        when(jwtTokenService.getAccessTokenTtlSeconds())
                .thenReturn(1800L);
        when(refreshTokenService.getRefreshTokenTtlSeconds())
                .thenReturn(2592000L);
        // 旧令牌没有首次签发时间，本轮刷新按当前时间起算，剩余有效期等于配置的 30 天。
        when(refreshTokenService.getRefreshTokenMaxLifetimeSeconds())
                .thenReturn(2592000L);
        when(redissonClient.getLock(expectedLockKey))
                .thenReturn(distributedLock);
        when(distributedLock.tryLock(5L, 30L, TimeUnit.SECONDS))
                .thenReturn(true);
        when(distributedLock.isHeldByCurrentThread())
                .thenReturn(true);

        AuthServiceImpl authService = new AuthServiceImpl(
                userServiceClient,
                mock(LoginAttemptService.class),
                mock(CaptchaService.class),
                jwtTokenService,
                refreshTokenService,
                accessTokenBlacklistService,
                new RefreshTokenLockService(redissonClient)
                , org.mockito.Mockito.mock(com.hbue.ordering.auth.service.EmailOwnershipService.class));

        RefreshTokenRequest request = new RefreshTokenRequest();
        request.setRefreshToken("old-refresh-token");

        LoginVO loginVO = authService.refreshAccessToken(request);

        assertEquals("new-access-token", loginVO.getAccessToken());
        assertEquals("new-refresh-token", loginVO.getRefreshToken());
        assertEquals(1800L, loginVO.getExpiresIn());
        assertEquals(2592000L, loginVO.getRefreshExpiresIn());

        // 分布式锁必须先于旧 Token 查询获取，并覆盖完整轮换与清理流程。
        org.mockito.InOrder inOrder = inOrder(
                redissonClient,
                distributedLock,
                refreshTokenService
        );
        inOrder.verify(redissonClient).getLock(expectedLockKey);
        inOrder.verify(distributedLock)
                .tryLock(5L, 30L, TimeUnit.SECONDS);
        inOrder.verify(refreshTokenService)
                .getRefreshTokenInfo("old-refresh-token");
        inOrder.verify(refreshTokenService)
                .consumeRefreshToken("old-refresh-token");
        inOrder.verify(distributedLock).isHeldByCurrentThread();
        inOrder.verify(distributedLock).unlock();
    }

    /**
     * 验证即使分布式锁意外失效，已被其它请求消费的旧令牌也不能再次轮换。
     */
    @Test
    void shouldRejectRefreshWhenOldTokenWasConsumedConcurrently() {
        UserServiceClient userServiceClient = mock(UserServiceClient.class);
        JwtTokenService jwtTokenService = mock(JwtTokenService.class);
        RefreshTokenService refreshTokenService =
                mock(RefreshTokenService.class);
        AccessTokenBlacklistService accessTokenBlacklistService =
                mock(AccessTokenBlacklistService.class);
        RefreshTokenLockService refreshTokenLockService =
                mock(RefreshTokenLockService.class);
        when(refreshTokenLockService.acquire("old-refresh-token"))
                .thenReturn(mock(RefreshTokenLockService.LockHandle.class));
        when(refreshTokenService.getRefreshTokenInfo("old-refresh-token"))
                .thenReturn(new RefreshTokenInfo(
                        5L,
                        "测试用户",
                        "CUSTOMER"
                ));
        when(userServiceClient.getUserById(5L)).thenReturn(ApiResponse.success(
                com.hbue.ordering.user.api.vo.UserBasicVO.builder().emailVerified(true).userId(5L).userUuid("12345678-1234-4234-8234-123456789abc")
                        .username("测试用户").roleCode("CUSTOMER").build()));
        when(jwtTokenService.createAccessToken(
                "12345678-1234-4234-8234-123456789abc",
                "测试用户",
                "CUSTOMER", 0L
        )).thenReturn("new-access-token");
        // 同上：按 7 参刷新链路重载打桩。
        when(refreshTokenService.createRefreshToken(
                eq(5L),
                eq("测试用户"),
                eq("CUSTOMER"), eq(0L), anyLong(),
                org.mockito.ArgumentMatchers.nullable(String.class),
                any()
        )).thenReturn("orphan-refresh-token");
        when(refreshTokenService.consumeRefreshToken("old-refresh-token"))
                .thenReturn(false);
        when(refreshTokenService.getRefreshTokenMaxLifetimeSeconds())
                .thenReturn(2592000L);

        AuthServiceImpl authService = new AuthServiceImpl(
                userServiceClient,
                mock(LoginAttemptService.class),
                mock(CaptchaService.class),
                jwtTokenService,
                refreshTokenService,
                accessTokenBlacklistService,
                refreshTokenLockService
                , org.mockito.Mockito.mock(com.hbue.ordering.auth.service.EmailOwnershipService.class));
        RefreshTokenRequest request = new RefreshTokenRequest();
        request.setRefreshToken("old-refresh-token");

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> authService.refreshAccessToken(request)
        );

        assertEquals(
                CommonErrorCode.UNAUTHORIZED,
                exception.getErrorCode()
        );
        verify(refreshTokenService)
                .deleteRefreshToken("orphan-refresh-token");
    }

    /**
     * 验证超过会话绝对期限的 Refresh Token 不能再换取新令牌。
     */
    @Test
    void shouldRejectRefreshAfterAbsoluteSessionLifetime() {
        UserServiceClient userServiceClient = mock(UserServiceClient.class);
        JwtTokenService jwtTokenService = mock(JwtTokenService.class);
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);
        RefreshTokenLockService refreshTokenLockService = mock(RefreshTokenLockService.class);
        when(refreshTokenLockService.acquire("old-refresh-token"))
                .thenReturn(mock(RefreshTokenLockService.LockHandle.class));
        // 会话在 31 天前签发，已超过 30 天绝对期限；单枚令牌本身尚未到期。
        long expiredSessionStart = System.currentTimeMillis() - 31L * 24 * 3600 * 1000;
        when(refreshTokenService.getRefreshTokenInfo("old-refresh-token"))
                .thenReturn(new RefreshTokenInfo(5L, "测试用户", "CUSTOMER", 0L, expiredSessionStart));
        when(refreshTokenService.getRefreshTokenMaxLifetimeSeconds()).thenReturn(2592000L);
        when(userServiceClient.getUserById(5L)).thenReturn(ApiResponse.success(
                com.hbue.ordering.user.api.vo.UserBasicVO.builder().emailVerified(true).userId(5L)
                        .userUuid("12345678-1234-4234-8234-123456789abc")
                        .username("测试用户").roleCode("CUSTOMER").credentialVersion(0L).build()));

        AuthServiceImpl authService = new AuthServiceImpl(
                userServiceClient,
                mock(LoginAttemptService.class),
                mock(CaptchaService.class),
                jwtTokenService,
                refreshTokenService,
                mock(AccessTokenBlacklistService.class),
                refreshTokenLockService,
                org.mockito.Mockito.mock(com.hbue.ordering.auth.service.EmailOwnershipService.class));
        RefreshTokenRequest request = new RefreshTokenRequest();
        request.setRefreshToken("old-refresh-token");

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> authService.refreshAccessToken(request)
        );

        assertEquals(CommonErrorCode.UNAUTHORIZED, exception.getErrorCode());
        // 必须让旧令牌失效，并且不得签发访问令牌或新的刷新令牌（按刷新链路 7 参重载校验）。
        verify(refreshTokenService).deleteRefreshToken("old-refresh-token");
        verify(refreshTokenService, never())
                .createRefreshToken(anyLong(), anyString(), anyString(), anyLong(), anyLong(),
                        org.mockito.ArgumentMatchers.nullable(String.class), any());
        verifyNoInteractions(jwtTokenService);
    }

    /**
     * 验证注销会先加入当前 Access Token 黑名单，再删除同一用户的 Refresh Token。
     */
    @Test
    void shouldBlacklistAccessTokenAndDeleteOwnedRefreshToken() {
        UserServiceClient userServiceClient = mock(UserServiceClient.class);
        JwtTokenService jwtTokenService = mock(JwtTokenService.class);
        RefreshTokenService refreshTokenService =
                mock(RefreshTokenService.class);
        AccessTokenBlacklistService accessTokenBlacklistService =
                mock(AccessTokenBlacklistService.class);
        Instant expiresAt = Instant.now().plusSeconds(600L);

        when(refreshTokenService.getRefreshTokenInfo("refresh-token"))
                .thenReturn(new RefreshTokenInfo(
                        5L,
                        "测试用户",
                        "CUSTOMER"
                ));

        AuthServiceImpl authService = new AuthServiceImpl(
                userServiceClient,
                mock(LoginAttemptService.class),
                mock(CaptchaService.class),
                jwtTokenService,
                refreshTokenService,
                accessTokenBlacklistService,
                mock(RefreshTokenLockService.class)
                , org.mockito.Mockito.mock(com.hbue.ordering.auth.service.EmailOwnershipService.class));
        RefreshTokenRequest request = new RefreshTokenRequest();
        request.setRefreshToken("refresh-token");
        Jwt accessToken = createAccessToken("5", "jti-5", expiresAt);

        authService.logout(request, accessToken);

        org.mockito.InOrder inOrder = inOrder(
                accessTokenBlacklistService,
                refreshTokenService
        );
        inOrder.verify(accessTokenBlacklistService)
                .blacklist("jti-5", expiresAt);
        inOrder.verify(refreshTokenService)
                .deleteRefreshToken("refresh-token");
    }

    /**
     * 验证不能使用当前用户的 Access Token 注销其他用户的 Refresh Token。
     */
    @Test
    void shouldRejectLogoutWhenRefreshTokenBelongsToAnotherUser() {
        UserServiceClient userServiceClient = mock(UserServiceClient.class);
        JwtTokenService jwtTokenService = mock(JwtTokenService.class);
        RefreshTokenService refreshTokenService =
                mock(RefreshTokenService.class);
        AccessTokenBlacklistService accessTokenBlacklistService =
                mock(AccessTokenBlacklistService.class);

        when(refreshTokenService.getRefreshTokenInfo("other-refresh-token"))
                .thenReturn(new RefreshTokenInfo(
                        8L,
                        "其他用户",
                        "CUSTOMER"
                ));

        AuthServiceImpl authService = new AuthServiceImpl(
                userServiceClient,
                mock(LoginAttemptService.class),
                mock(CaptchaService.class),
                jwtTokenService,
                refreshTokenService,
                accessTokenBlacklistService,
                mock(RefreshTokenLockService.class)
                , org.mockito.Mockito.mock(com.hbue.ordering.auth.service.EmailOwnershipService.class));
        RefreshTokenRequest request = new RefreshTokenRequest();
        request.setRefreshToken("other-refresh-token");

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> authService.logout(
                        request,
                        createAccessToken(
                                "5",
                                "jti-5",
                                Instant.now().plusSeconds(600L)
                        )
                )
        );
        assertEquals(
                CommonErrorCode.FORBIDDEN,
                exception.getErrorCode()
        );

        verify(accessTokenBlacklistService, never())
                .blacklist(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.any());
        verify(refreshTokenService, never())
                .deleteRefreshToken("other-refresh-token");
    }

    /**
     * 创建含有用户 ID、jti 和有效期的访问令牌测试对象。
     *
     * @param userId    JWT subject
     * @param tokenId   JWT jti
     * @param expiresAt JWT 过期时间
     * @return 测试用 JWT
     */
    private Jwt createAccessToken(
            String userId,
            String tokenId,
            Instant expiresAt
    ) {
        // 构造资源服务器认证后会提供给 Controller 和 Service 的 JWT 主体。
        return Jwt.withTokenValue("access-token")
                .header("alg", "RS256")
                .subject(userId)
                .claim("jti", tokenId)
                .issuedAt(Instant.now())
                .expiresAt(expiresAt)
                .build();
    }

    /**
     * 创建认证业务服务测试对象。
     *
     * @param userServiceClient 用户服务远程调用客户端
     * @return 认证业务服务
     */
    private AuthServiceImpl createAuthService(
            UserServiceClient userServiceClient
    ) {
        // 其它测试不验证登录限流时，使用默认未锁定的 Mockito 测试替身。
        return createAuthService(
                userServiceClient,
                mock(LoginAttemptService.class)
        );
    }

    /**
     * 创建可注入指定登录失败保护行为的认证服务测试对象。
     *
     * @param userServiceClient   用户服务远程调用客户端
     * @param loginAttemptService 登录失败保护服务测试替身
     * @return 认证业务服务
     */
    private AuthServiceImpl createAuthService(
            UserServiceClient userServiceClient,
            LoginAttemptService loginAttemptService
    ) {
        // 登录相关测试默认验证码校验通过，避免每个用例都重复打桩。
        CaptchaService captchaService = mock(CaptchaService.class);
        when(captchaService.verify(any(), any())).thenReturn(true);

        // 登录失败测试不会执行 Token 服务，使用 Mockito 隔离外部依赖。
        return new AuthServiceImpl(
                userServiceClient,
                loginAttemptService,
                captchaService,
                mock(JwtTokenService.class),
                mock(RefreshTokenService.class),
                mock(AccessTokenBlacklistService.class),
                mock(RefreshTokenLockService.class)
                , org.mockito.Mockito.mock(com.hbue.ordering.auth.service.EmailOwnershipService.class));
    }

    /**
     * 验证验证码错误时登录直接失败，且不触发账号锁定相关状态变更。
     */
    @Test
    void shouldRejectLoginWhenCaptchaIsInvalid() {
        UserServiceClient userServiceClient = mock(UserServiceClient.class);
        LoginAttemptService loginAttemptService =
                mock(LoginAttemptService.class);
        CaptchaService captchaService = mock(CaptchaService.class);
        when(captchaService.verify("captcha-id", "wrong")).thenReturn(false);

        AuthServiceImpl authService = new AuthServiceImpl(
                userServiceClient,
                loginAttemptService,
                captchaService,
                mock(JwtTokenService.class),
                mock(RefreshTokenService.class),
                mock(AccessTokenBlacklistService.class),
                mock(RefreshTokenLockService.class)
                , org.mockito.Mockito.mock(com.hbue.ordering.auth.service.EmailOwnershipService.class));
        LoginRequest request = new LoginRequest();
        request.setAccount("test-user");
        request.setPassword("any-password");
        request.setCaptchaId("captcha-id");
        request.setCaptchaCode("wrong");

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> authService.login(request)
        );

        assertEquals(
                CommonErrorCode.BAD_REQUEST,
                exception.getErrorCode()
        );

        // 验证码错误不能计入账号失败次数，也不能调用用户服务校验密码。
        verifyNoInteractions(userServiceClient);
        verifyNoInteractions(loginAttemptService);
    }

    @Test
    void oldRefreshTokenCannotMintNewSessionAfterRecovery() {
        var users = mock(UserServiceClient.class);
        var refresh = mock(RefreshTokenService.class);
        var lock = mock(RefreshTokenLockService.class);
        var jwt = mock(JwtTokenService.class);
        when(lock.acquire("old-token")).thenReturn(mock(RefreshTokenLockService.LockHandle.class));
        when(refresh.getRefreshTokenInfo("old-token")).thenReturn(new RefreshTokenInfo(9L, "同学", "CUSTOMER", 0));
        when(users.getUserById(9L)).thenReturn(ApiResponse.success(com.hbue.ordering.user.api.vo.UserBasicVO.builder().emailVerified(true)
                .userId(9L).userUuid("12345678-1234-4234-8234-123456789abc").credentialVersion(1L).build()));
        var auth = new AuthServiceImpl(users, mock(LoginAttemptService.class), mock(CaptchaService.class), jwt, refresh, mock(AccessTokenBlacklistService.class), lock, org.mockito.Mockito.mock(com.hbue.ordering.auth.service.EmailOwnershipService.class));
        var request = new RefreshTokenRequest();
        request.setRefreshToken("old-token");
        // 未打「被踢」标记（改密码找回场景）：文案维持密码重置语义。
        var thrown = assertThrows(BusinessException.class, () -> auth.refreshAccessToken(request));
        org.junit.jupiter.api.Assertions.assertEquals("登录密码已重置，请重新登录", thrown.getMessage());
        verify(refresh).deleteRefreshToken("old-token");
        verifyNoInteractions(jwt);
    }

    @Test
    void refreshMismatchWithKickFlagReportsForcedOffline() {
        // 刷新时凭据版本不一致且「被踢」标记在：文案必须准确告知是被管理员强制下线，
        // 而不是误报成密码重置——这是客户端 toast 的文案来源。
        var users = mock(UserServiceClient.class);
        var refresh = mock(RefreshTokenService.class);
        var lock = mock(RefreshTokenLockService.class);
        var jwt = mock(JwtTokenService.class);
        when(lock.acquire("old-token")).thenReturn(mock(RefreshTokenLockService.LockHandle.class));
        when(refresh.getRefreshTokenInfo("old-token")).thenReturn(new RefreshTokenInfo(9L, "同学", "CUSTOMER", 0));
        when(users.getUserById(9L)).thenReturn(ApiResponse.success(com.hbue.ordering.user.api.vo.UserBasicVO.builder().emailVerified(true)
                .userId(9L).userUuid("12345678-1234-4234-8234-123456789abc").credentialVersion(1L).sessionRevoked(true).build()));
        var auth = new AuthServiceImpl(users, mock(LoginAttemptService.class), mock(CaptchaService.class), jwt, refresh, mock(AccessTokenBlacklistService.class), lock, org.mockito.Mockito.mock(com.hbue.ordering.auth.service.EmailOwnershipService.class));
        var request = new RefreshTokenRequest();
        request.setRefreshToken("old-token");
        var thrown = assertThrows(BusinessException.class, () -> auth.refreshAccessToken(request));
        org.junit.jupiter.api.Assertions.assertEquals("您的账号已被管理员强制下线，请重新登录", thrown.getMessage());
        verify(refresh).deleteRefreshToken("old-token");
        verifyNoInteractions(jwt);
    }


    @Test
    void unverifiedPasswordLoginReturnsOnlyEnrollmentProof() {
        var users = mock(UserServiceClient.class);
        var attempts = mock(LoginAttemptService.class);
        var captcha = mock(CaptchaService.class);
        var jwt = mock(JwtTokenService.class);
        var refresh = mock(RefreshTokenService.class);
        var ownership = mock(com.hbue.ordering.auth.service.EmailOwnershipService.class);
        var user = com.hbue.ordering.user.api.vo.UserBasicVO.builder().userId(9L).roleCode("CUSTOMER").emailVerified(false).build();
        when(captcha.verify("image", "abcd")).thenReturn(true);
        when(users.authenticate(any())).thenReturn(ApiResponse.success(user));
        when(ownership.challenge(user)).thenReturn(new com.hbue.ordering.user.api.vo.EmailEnrollmentChallengeVO("a".repeat(64), "CUSTOMER", 600));
        var service = new AuthServiceImpl(users, attempts, captcha, jwt, refresh, mock(AccessTokenBlacklistService.class), mock(RefreshTokenLockService.class), ownership);
        var request = new LoginRequest();
        request.setAccount("1234567890");
        request.setPassword("correct-password");
        request.setCaptchaId("image");
        request.setCaptchaCode("abcd");
        var result = service.login(request);
        assertTrue(result.isEmailVerificationRequired());
        assertEquals("a".repeat(64), result.getEmailVerificationToken());
        org.junit.jupiter.api.Assertions.assertNull(result.getAccessToken());
        org.junit.jupiter.api.Assertions.assertNull(result.getRefreshToken());
        verifyNoInteractions(jwt, refresh);
    }

    @Test
    void unverifiedIdentityCannotRenewExistingSession() {
        var users = mock(UserServiceClient.class);
        var refresh = mock(RefreshTokenService.class);
        var jwt = mock(JwtTokenService.class);
        var lock = mock(RefreshTokenLockService.class);
        when(refresh.getRefreshTokenInfo("old-token")).thenReturn(new com.hbue.ordering.auth.model.RefreshTokenInfo(9L, "user", "CUSTOMER"));
        when(users.getUserById(9L)).thenReturn(ApiResponse.success(com.hbue.ordering.user.api.vo.UserBasicVO.builder().userId(9L).emailVerified(false).build()));
        var service = new AuthServiceImpl(users, mock(LoginAttemptService.class), mock(CaptchaService.class), jwt, refresh, mock(AccessTokenBlacklistService.class), lock, org.mockito.Mockito.mock(com.hbue.ordering.auth.service.EmailOwnershipService.class));
        var request = new RefreshTokenRequest();
        request.setRefreshToken("old-token");
        assertThrows(BusinessException.class, () -> service.refreshAccessToken(request));
        verify(refresh).deleteRefreshToken("old-token");
        verifyNoInteractions(jwt);
    }

    @Test
    void registrationPassesEmailProofToUserService() {
        var users = mock(UserServiceClient.class);
        var expected = com.hbue.ordering.user.api.vo.UserBasicVO.builder().userId(9L).emailVerified(true).build();
        when(users.register(any())).thenReturn(ApiResponse.success(expected));
        var service = createAuthService(users, mock(LoginAttemptService.class));
        var request = new com.hbue.ordering.auth.dto.request.RegisterRequest();
        request.setUsername("校园用户");
        request.setEmail(" USER@Example.com ");
        request.setPassword("password");
        request.setEmailVerificationToken("a".repeat(64));
        assertEquals(expected, service.register(request));
        var command = org.mockito.ArgumentCaptor.forClass(com.hbue.ordering.user.api.dto.UserRegisterCommand.class);
        verify(users).register(command.capture());
        assertEquals("a".repeat(64), command.getValue().getEmailVerificationToken());
        assertEquals("user@example.com", command.getValue().getEmail());
    }

    /**
     * 注册冲突必须原样透传用户服务的码与状态。
     *
     * <p>压平成 {@code COMMON_400} 会让注册页无法判断是昵称还是邮箱被占用，
     * 学生只能两栏都改一遍。这里断言码值与 HTTP 状态都来自下游。</p>
     */
    @Test
    void registrationKeepsDownstreamConflictCodeAndStatus() {
        var users = mock(UserServiceClient.class);
        when(users.register(any())).thenReturn(ApiResponse.failure(
                com.hbue.ordering.user.api.error.UserErrorCode.EMAIL_TAKEN));
        var service = createAuthService(users, mock(LoginAttemptService.class));
        var request = new com.hbue.ordering.auth.dto.request.RegisterRequest();
        request.setUsername("校园用户");
        request.setEmail("user@example.com");
        request.setPassword("password");
        request.setEmailVerificationToken("a".repeat(64));
        BusinessException error = assertThrows(BusinessException.class, () -> service.register(request));
        assertEquals("USER_409_11", error.getErrorCode().code());
        assertEquals(409, error.getErrorCode().httpStatus());
        assertEquals("该邮箱已被注册，请换一个邮箱或直接登录", error.getMessage());
    }

    /**
     * 用户服务自身故障仍然按 503 处理，不得把 {@code COMMON_500} 当业务码透传给学生。
     */
    @Test
    void registrationMapsInfrastructureFailureToServiceUnavailable() {
        var users = mock(UserServiceClient.class);
        when(users.register(any())).thenReturn(ApiResponse.failure(CommonErrorCode.INTERNAL_ERROR, "用户服务暂时不可用"));
        var service = createAuthService(users, mock(LoginAttemptService.class));
        var request = new com.hbue.ordering.auth.dto.request.RegisterRequest();
        request.setUsername("校园用户");
        request.setEmail("user@example.com");
        request.setPassword("password");
        request.setEmailVerificationToken("a".repeat(64));
        BusinessException error = assertThrows(BusinessException.class, () -> service.register(request));
        assertEquals(CommonErrorCode.SERVICE_UNAVAILABLE, error.getErrorCode());
    }
}
