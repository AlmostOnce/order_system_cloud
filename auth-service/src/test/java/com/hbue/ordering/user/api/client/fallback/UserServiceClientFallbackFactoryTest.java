package com.hbue.ordering.user.api.client.fallback;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.error.RemoteErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.user.api.client.UserServiceClient;
import com.hbue.ordering.user.api.dto.UserPasswordVerifyCommand;
import com.hbue.ordering.user.api.vo.UserBasicVO;
import feign.FeignException;
import feign.Request;
import feign.RequestTemplate;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 用户服务 Feign 降级工厂测试。
 *
 * @author order-system
 * @date 2026-09-25
 */
class UserServiceClientFallbackFactoryTest {

    /**
     * 验证用户服务拒绝凭据时保留未授权结果，而不是转换成系统异常。
     */
    @Test
    void shouldPreserveUnauthorizedWhenUserServiceRejectsCredentials() {
        UserServiceClientFallbackFactory fallbackFactory =
                new UserServiceClientFallbackFactory();
        Request request = Request.create(
                Request.HttpMethod.POST,
                "http://user-service/users/authenticate",
                Map.of(),
                Request.Body.empty(),
                new RequestTemplate()
        );
        FeignException cause = new FeignException.Unauthorized(
                "用户服务拒绝登录凭据",
                request,
                new byte[0],
                Map.of()
        );

        UserServiceClient fallback = fallbackFactory.create(cause);
        ApiResponse<UserBasicVO> response = fallback.authenticate(
                new UserPasswordVerifyCommand()
        );

        assertEquals(
                CommonErrorCode.UNAUTHORIZED.code(),
                response.getCode()
        );
        assertEquals("用户名或密码错误", response.getMessage());
    }

    /**
     * 验证用户服务调用发生故障时返回服务暂不可用结果。
     */
    @Test
    void shouldReturnServiceUnavailableWhenUserServiceCallFails() {
        UserServiceClientFallbackFactory fallbackFactory =
                new UserServiceClientFallbackFactory();

        UserServiceClient fallback = fallbackFactory.create(
                new IllegalStateException("connection refused")
        );
        ApiResponse<UserBasicVO> response = fallback.authenticate(
                new UserPasswordVerifyCommand()
        );

        assertEquals(
                CommonErrorCode.SERVICE_UNAVAILABLE.code(),
                response.getCode()
        );
    }

    /**
     * 验证下游业务失败不会被降级成「服务暂不可用」。
     *
     * <p>开启 {@code feign.sentinel.enabled} 后，调用处理器会把
     * {@code RemoteErrorDecoder} 还原出的业务异常一并交给降级工厂。降级工厂必须
     * 原样抛回，否则「邮箱已被占用」这类可区分的原因会被替换成笼统的可用性提示，
     * 前端又退回到只能提示「稍后重试」。本用例同时锁定码值、提示与 HTTP 状态
     * 三者都不被改写。</p>
     */
    @Test
    void shouldRethrowRemoteBusinessFailureInsteadOfDegrading() {
        UserServiceClientFallbackFactory fallbackFactory =
                new UserServiceClientFallbackFactory();
        BusinessException businessFailure = new BusinessException(
                RemoteErrorCode.of("USER_409_03", "邮箱已被占用", 409)
        );

        BusinessException thrown = assertThrows(
                BusinessException.class,
                () -> fallbackFactory.create(businessFailure)
        );

        // 必须是同一个实例：重新包装会丢掉调用方 catch 时的引用与原始堆栈。
        assertSame(businessFailure, thrown);
        assertEquals("USER_409_03", thrown.getErrorCode().code());
        assertEquals("邮箱已被占用", thrown.getErrorCode().message());
        assertEquals(409, thrown.getErrorCode().httpStatus());
    }
}
