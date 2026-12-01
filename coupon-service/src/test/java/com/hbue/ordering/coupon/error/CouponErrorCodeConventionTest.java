package com.hbue.ordering.coupon.error;

import com.hbue.ordering.coupon.api.error.CouponErrorCode;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 优惠券业务错误码的约定校验。
 *
 * <p>码值格式为 {@code COUPON_409_05}，第二段即 HTTP 状态。该测试守住三件事：
 * 码值是「域_状态_序号」三段、状态段与 {@link CouponErrorCode#httpStatus()} 一致、
 * 枚举内不出现重复码值。</p>
 *
 * <p>重复码值的后果比想象中重：学生端按码分支时，两个语义不同的失败会走进同一个
 * 引导分支，例如「券已过期」被当成「未达门槛」提示去加购，越引导越错。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
class CouponErrorCodeConventionTest {

    /**
     * 码值应为「域_状态_序号」三段。
     */
    private static final int EXPECTED_SEGMENTS = 3;

    /**
     * 状态段在三段码值中的下标。
     */
    private static final int STATUS_SEGMENT_INDEX = 1;

    /**
     * 校验每个优惠券错误码的状态段与声明值一致，且落在业务拒绝区间。
     */
    @Test
    void shouldDeclareHttpStatusMatchingCodeSegment() {
        for (CouponErrorCode errorCode : CouponErrorCode.values()) {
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
        for (CouponErrorCode errorCode : CouponErrorCode.values()) {
            assertTrue(codes.add(errorCode.code()),
                    "重复的优惠券错误码：" + errorCode.code());
            assertTrue(errorCode.message() != null && !errorCode.message().isBlank(),
                    errorCode.code() + " 缺少默认提示");
        }
    }
}
