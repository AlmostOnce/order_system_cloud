package com.hbue.ordering.ai.support;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AI 错误码约定校验。
 *
 * <p>码值采用「AI_状态_序号」三段格式，状态段必须与 httpStatus() 一致，避免新增
 * 错误码后统一异常处理器返回错误的状态码。这里也守住码值唯一和默认文案非空，
 * 前者防止调用方分支撞码，后者避免前端退化成只有数字的通用提示。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
class AiErrorCodeConventionTest {

    /**
     * 码值应为「域_状态_序号」三段。
     */
    private static final int EXPECTED_SEGMENTS = 3;

    /**
     * 状态段在三段码值中的下标。
     */
    private static final int STATUS_SEGMENT_INDEX = 1;

    /**
     * 校验每个错误码的状态段与 httpStatus 一致，并落在合法错误区间。
     */
    @Test
    void shouldDeclareHttpStatusMatchingCodeSegment() {
        for (AiErrorCode errorCode : AiErrorCode.values()) {
            String[] segments = errorCode.code().split("_");
            assertEquals(EXPECTED_SEGMENTS, segments.length,
                    errorCode.code() + " 不是「域_状态_序号」格式");
            assertEquals("AI", segments[0], errorCode.code() + " 的域名必须是 AI");

            int statusInCode = Integer.parseInt(segments[STATUS_SEGMENT_INDEX]);
            assertEquals(statusInCode, errorCode.httpStatus(),
                    errorCode.code() + " 的码值状态段与 httpStatus 不一致");
            assertTrue(statusInCode >= 400 && statusInCode <= 599,
                    errorCode.code() + " 必须声明 4xx 或 5xx 状态");
        }
    }

    /**
     * 校验码值唯一且默认提示非空。
     */
    @Test
    void shouldUseUniqueCodeAndNonBlankMessage() {
        Set<String> codes = new HashSet<>();
        for (AiErrorCode errorCode : AiErrorCode.values()) {
            assertTrue(codes.add(errorCode.code()), "重复的 AI 错误码：" + errorCode.code());
            assertTrue(errorCode.message() != null && !errorCode.message().isBlank(),
                    errorCode.code() + " 缺少默认提示");
        }
    }
}
