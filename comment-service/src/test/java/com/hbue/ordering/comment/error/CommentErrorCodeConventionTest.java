package com.hbue.ordering.comment.error;

import com.hbue.ordering.comment.api.error.CommentErrorCode;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 评价业务错误码的约定校验。
 *
 * <p>守住三件事：码值是「域_状态_序号」三段、状态段与 {@link CommentErrorCode#httpStatus()}
 * 一致、码值唯一。另加一条与学生端耦合的约束：不得使用 401——学生端见到 401 会刷新令牌
 * 并重放请求，把「已经评价过」当成「登录过期」处理。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
class CommentErrorCodeConventionTest {

    /**
     * 码值应为「域_状态_序号」三段。
     */
    private static final int EXPECTED_SEGMENTS = 3;

    /**
     * 状态段在三段码值中的下标。
     */
    private static final int STATUS_SEGMENT_INDEX = 1;

    /**
     * 登录失效专用状态，业务失败不得使用。
     */
    private static final int HTTP_STATUS_UNAUTHORIZED = 401;

    /**
     * 校验每个错误码的状态段与声明值一致，且落在业务拒绝区间。
     */
    @Test
    void shouldDeclareHttpStatusMatchingCodeSegment() {
        for (CommentErrorCode errorCode : CommentErrorCode.values()) {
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
        for (CommentErrorCode errorCode : CommentErrorCode.values()) {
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
        for (CommentErrorCode errorCode : CommentErrorCode.values()) {
            assertTrue(codes.add(errorCode.code()),
                    "重复的评价错误码：" + errorCode.code());
            assertTrue(errorCode.message() != null && !errorCode.message().isBlank(),
                    errorCode.code() + " 缺少默认提示");
        }
    }
}
