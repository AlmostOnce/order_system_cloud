package com.hbue.ordering.order.error;

import com.hbue.ordering.order.api.error.OrderErrorCode;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 订单业务错误码的约定校验。
 *
 * <p>码值格式为 {@code ORDER_409_02}，第二段即 HTTP 状态。该测试守住四件事：
 * 码值是「域_状态_序号」三段、状态段与 {@link OrderErrorCode#httpStatus()} 一致、
 * 枚举内不出现重复码值、以及状态码不是 401。</p>
 *
 * <p>401 这一条看似多余，实际防的是一次真实事故模式：学生端 {@code sendWithRefresh}
 * 见到 401 就判定登录失效、清空凭据并轮换令牌。如果哪天有人觉得「订单状态不对」
 * 应该返回 401，改动的后果不是提示变差，而是学生被静默登出——而且他刚刚还在付款。</p>
 *
 * <p>重复码值同样有实际代价：前端按码分支时两个语义不同的失败会走进同一个引导分支，
 * 例如把「已超过售后期限」当成「状态不支持退款」，引导用户反复刷新一个永远不会变的页面。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
class OrderErrorCodeConventionTest {

    /**
     * 码值应为「域_状态_序号」三段。
     */
    private static final int EXPECTED_SEGMENTS = 3;

    /**
     * 状态段在三段码值中的下标。
     */
    private static final int STATUS_SEGMENT_INDEX = 1;

    /**
     * 会让学生端误判为登录失效、触发令牌轮换的状态码。
     */
    private static final int UNAUTHORIZED = 401;

    /**
     * 校验每个订单错误码的状态段与声明值一致，且落在业务拒绝区间。
     */
    @Test
    void shouldDeclareHttpStatusMatchingCodeSegment() {
        for (OrderErrorCode errorCode : OrderErrorCode.values()) {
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
     * 校验码值唯一，且提示文案非空——空文案会让前端退化成状态码通用提示。
     */
    @Test
    void shouldUseUniqueCodeAndNonBlankMessage() {
        Set<String> codes = new HashSet<>();
        for (OrderErrorCode errorCode : OrderErrorCode.values()) {
            assertTrue(codes.add(errorCode.code()),
                    "重复的订单错误码：" + errorCode.code());
            assertTrue(errorCode.message() != null && !errorCode.message().isBlank(),
                    errorCode.code() + " 缺少默认提示");
        }
    }

    /**
     * 订单业务失败一律不得使用 401：学生端会把登录凭据清掉。
     */
    @Test
    void shouldNeverUseUnauthorizedStatus() {
        for (OrderErrorCode errorCode : OrderErrorCode.values()) {
            assertNotEquals(UNAUTHORIZED, errorCode.httpStatus(),
                    errorCode.code() + " 不能使用 401：学生端会误判为登录失效并清空凭据");
        }
    }
}
