package com.hbue.ordering.user.error;

import com.hbue.ordering.user.api.error.UserErrorCode;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用户资产业务错误码的约定校验。
 *
 * <p>除格式与状态一致性外，这里额外守住一条安全约束：支付密码相关的失败
 * <b>不得</b>使用 401。学生端 {@code common/http.uts} 的续期逻辑见到 401 就会
 * 刷新令牌并重放请求，把「密码输错」误当成「登录过期」，既掩盖真实原因，
 * 又白白触发一次令牌轮换。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
class UserErrorCodeConventionTest {

    /**
     * 码值应为「域_状态_序号」三段。
     */
    private static final int EXPECTED_SEGMENTS = 3;

    /**
     * 状态段在三段码值中的下标。
     */
    private static final int STATUS_SEGMENT_INDEX = 1;

    /**
     * 登录失效专用状态，支付凭据类错误不得使用。
     */
    private static final int HTTP_STATUS_UNAUTHORIZED = 401;

    /**
     * 校验每个用户错误码的状态段与声明值一致，且落在业务拒绝区间。
     */
    @Test
    void shouldDeclareHttpStatusMatchingCodeSegment() {
        for (UserErrorCode errorCode : UserErrorCode.values()) {
            String[] segments = errorCode.code().split("_");
            assertEquals(EXPECTED_SEGMENTS, segments.length,
                    errorCode.code() + " 不是「域_状态_序号」格式");

            int statusInCode = Integer.parseInt(segments[STATUS_SEGMENT_INDEX]);
            assertEquals(statusInCode, errorCode.httpStatus(),
                    errorCode.code() + " 的码值状态段与 httpStatus 不一致");

            assertTrue(statusInCode >= 400 && statusInCode <= 499,
                    errorCode.code() + " 属于业务拒绝，应使用 4xx");
        }
    }

    /**
     * 校验支付密码类错误不使用 401，避免学生端误判为登录失效并触发续期。
     */
    @Test
    void shouldNotUseUnauthorizedForPayPasswordFailures() {
        for (UserErrorCode errorCode : UserErrorCode.values()) {
            if (!errorCode.name().startsWith("PAY_PASSWORD")) {
                continue;
            }
            assertNotEquals(HTTP_STATUS_UNAUTHORIZED, errorCode.httpStatus(),
                    errorCode.code() + " 不能使用 401，否则学生端会误判为登录失效");
        }
    }

    /**
     * 校验码值唯一，且提示文案非空。
     */
    @Test
    void shouldUseUniqueCodeAndNonBlankMessage() {
        Set<String> codes = new HashSet<>();
        for (UserErrorCode errorCode : UserErrorCode.values()) {
            assertTrue(codes.add(errorCode.code()),
                    "重复的用户错误码：" + errorCode.code());
            assertTrue(errorCode.message() != null && !errorCode.message().isBlank(),
                    errorCode.code() + " 缺少默认提示");
        }
    }
}
