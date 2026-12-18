package com.hbue.ordering.ai.support;

import org.junit.jupiter.api.Test;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;

import java.net.ConnectException;
import java.net.SocketTimeoutException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 瞬时失败判定单元测试。
 *
 * <p>固定 P0-3 的重试边界：只有连接、超时、限流与服务端错误可以重试；参数错误、
 * 鉴权失败与未知异常不重试，避免把确定性失败放大成重复计费。测试不依赖任何模型
 * 提供方，可离线运行。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
class AiTransientFailureClassifierTest {

    /**
     * 被测判定器。
     */
    private final AiTransientFailureClassifier classifier = new AiTransientFailureClassifier();

    /**
     * Spring AI 的瞬时异常应判定为可重试。
     */
    @Test
    void shouldTreatTransientAiExceptionAsRetryable() {
        assertTrue(classifier.isTransient(new TransientAiException("timeout")));
    }

    /**
     * Spring AI 的确定性异常应判定为不可重试。
     */
    @Test
    void shouldTreatNonTransientAiExceptionAsNotRetryable() {
        assertFalse(classifier.isTransient(new NonTransientAiException("bad request")));
    }

    /**
     * 读写超时属于瞬时失败。
     */
    @Test
    void shouldTreatSocketTimeoutAsRetryable() {
        assertTrue(classifier.isTransient(new SocketTimeoutException("read timed out")));
    }

    /**
     * 被运行时异常包装的连接失败仍应识别为瞬时失败。
     */
    @Test
    void shouldTreatWrappedConnectExceptionAsRetryable() {
        assertTrue(classifier.isTransient(new RuntimeException("io", new ConnectException("refused"))));
    }

    /**
     * 参数错误属于确定性失败，不应重试。
     */
    @Test
    void shouldTreatIllegalArgumentAsNotRetryable() {
        assertFalse(classifier.isTransient(new IllegalArgumentException("invalid parameter")));
    }

    /**
     * 未知异常按不可重试处理，避免在上游故障时放大流量。
     */
    @Test
    void shouldTreatUnknownFailureAsNotRetryable() {
        assertFalse(classifier.isTransient(new IllegalStateException("unknown")));
    }
}
