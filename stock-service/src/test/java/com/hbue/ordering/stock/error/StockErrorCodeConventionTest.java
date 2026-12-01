package com.hbue.ordering.stock.error;

import com.hbue.ordering.stock.api.error.StockErrorCode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 库存业务错误码的约定校验。
 *
 * <p>库存码值格式为 {@code STOCK_409_01}，第二段即 HTTP 状态。
 * 该测试保证码值与 {@link StockErrorCode#httpStatus()} 不会各说各话——
 * 两者一旦不一致，调用方按码值推断状态和按方法返回值推断状态会得到相反结论。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
class StockErrorCodeConventionTest {

    /**
     * 码值应为「域_状态_序号」三段。
     */
    private static final int EXPECTED_SEGMENTS = 3;

    /**
     * 状态段在三段码值中的下标。
     */
    private static final int STATUS_SEGMENT_INDEX = 1;

    /**
     * 校验每个库存错误码的状态段与声明值一致，且落在业务拒绝区间。
     */
    @Test
    void shouldDeclareHttpStatusMatchingCodeSegment() {
        for (StockErrorCode errorCode : StockErrorCode.values()) {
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
}
