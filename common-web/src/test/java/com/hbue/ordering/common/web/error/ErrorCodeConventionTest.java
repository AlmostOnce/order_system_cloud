package com.hbue.ordering.common.web.error;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 通用错误码的约定校验。
 *
 * <p>统一异常处理器改为读取 {@link CommonErrorCode#httpStatus()} 后，
 * 错误码与 HTTP 状态的一致性不再由处理器保证，改由本测试兜住。
 * 新增通用码若忘记声明状态，这里会失败，而不是等到线上返回 500 才发现。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
class ErrorCodeConventionTest {

    /**
     * 码值中的状态段长度：{@code COMMON_400} 的状态段为 3 位。
     */
    private static final int STATUS_DIGITS = 3;

    /**
     * 校验每个非成功码都声明了 4xx/5xx，且与码值中的状态段一致。
     */
    @Test
    void shouldDeclareHttpStatusMatchingCodeForEveryErrorCode() {
        for (CommonErrorCode errorCode : CommonErrorCode.values()) {
            if (errorCode == CommonErrorCode.SUCCESS) {
                continue;
            }

            int status = errorCode.httpStatus();
            assertTrue(status >= 400 && status <= 599,
                    errorCode.code() + " 必须声明 4xx 或 5xx，实际为 " + status);

            String code = errorCode.code();
            String statusSegment = code.substring(code.length() - STATUS_DIGITS);
            assertEquals(Integer.parseInt(statusSegment), status,
                    errorCode.code() + " 的码值状态段与 httpStatus 不一致");
        }
    }

    /**
     * 成功码固定为 200，不参与错误状态区间校验。
     */
    @Test
    void shouldUseOkForSuccessCode() {
        assertEquals(200, CommonErrorCode.SUCCESS.httpStatus());
    }
}
