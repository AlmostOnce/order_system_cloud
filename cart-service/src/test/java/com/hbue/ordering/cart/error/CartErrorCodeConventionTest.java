package com.hbue.ordering.cart.error;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 购物车业务错误码的约定校验。
 *
 * <p>除格式与状态一致性外，这里额外守住两条与学生端耦合的约束：</p>
 *
 * <ul>
 *   <li>不得使用 401：学生端 {@code common/http.uts} 见到 401 会刷新令牌并重放请求，
 *       把「规格失效」当成「登录过期」，既掩盖原因又多消耗一次令牌轮换；</li>
 *   <li>不得出现重复码值：加购失败的分支引导（重选规格 / 换窗口 / 刷新菜单 / 删减）
 *       全靠码值区分，重复即等于把学生引到错误动作上。</li>
 * </ul>
 *
 * @author order-system
 * @date 2026-12-01
 */
class CartErrorCodeConventionTest {

    /**
     * 码值应为「域_状态_序号」三段。
     */
    private static final int EXPECTED_SEGMENTS = 3;

    /**
     * 状态段在三段码值中的下标。
     */
    private static final int STATUS_SEGMENT_INDEX = 1;

    /**
     * 登录失效专用状态，购物车业务失败不得使用。
     */
    private static final int HTTP_STATUS_UNAUTHORIZED = 401;

    /**
     * 校验每个错误码的状态段与声明值一致，且落在业务拒绝区间。
     */
    @Test
    void shouldDeclareHttpStatusMatchingCodeSegment() {
        for (CartErrorCode errorCode : CartErrorCode.values()) {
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
     * 校验没有码值使用 401，避免学生端把业务失败误判为登录失效。
     */
    @Test
    void shouldNotUseUnauthorized() {
        for (CartErrorCode errorCode : CartErrorCode.values()) {
            assertNotEquals(HTTP_STATUS_UNAUTHORIZED, errorCode.httpStatus(),
                    errorCode.code() + " 不能使用 401，否则学生端会误判为登录失效");
        }
    }

    /**
     * 校验码值唯一，且提示文案非空——空文案会让前端退化成状态码通用提示。
     */
    @Test
    void shouldUseUniqueCodeAndNonBlankMessage() {
        Set<String> codes = new HashSet<>();
        for (CartErrorCode errorCode : CartErrorCode.values()) {
            assertTrue(codes.add(errorCode.code()),
                    "重复的购物车错误码：" + errorCode.code());
            assertTrue(errorCode.message() != null && !errorCode.message().isBlank(),
                    errorCode.code() + " 缺少默认提示");
        }
    }
}
