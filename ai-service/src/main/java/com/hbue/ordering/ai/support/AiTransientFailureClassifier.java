package com.hbue.ordering.ai.support;

import com.openai.errors.InternalServerException;
import com.openai.errors.OpenAIIoException;
import com.openai.errors.OpenAIRetryableException;
import com.openai.errors.OpenAIServiceException;
import com.openai.errors.RateLimitException;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;

/**
 * 模型调用失败的瞬时性判定。
 *
 * <p>重试只对「同一请求再发一次可能成功」的失败有意义。连接被拒、读写超时、连接重置、
 * 429 限流与 5xx 服务端错误属于这一类；参数非法、鉴权失败、模型不存在、请求体超限
 * 属于确定性失败，重试只会重复计费并把一次错误放大成多次错误。本类把判定收口在
 * 一处，网关据此决定是否在同一模型跳内重试。</p>
 *
 * <p><b>判定顺序</b>：沿异常原因链逐层检查。{@link NonTransientAiException} 一旦出现
 * 直接判定不可重试；其余类型先记录「见过瞬时失败」，继续向原因链深处检查，直到遇到
 * 明确的非瞬时类型或链结束。这样可以识别 Spring AI 包装后的底层连接异常，也不会
 * 把「瞬时异常包装了参数异常」误判为可重试。</p>
 *
 * <p><b>未知异常按不可重试处理</b>：没有命中任何已知类型时返回 false。理由是非瞬时
 * 判定错误的代价是一次额外调用与重复计费，而把确定性错误重试三次的代价更高，且会
 * 在上游故障时放大流量。</p>
 *
 * <p>本类不读取异常消息文本：不同提供方的文案不稳定，而且消息里可能包含请求地址或
 * 密钥配置片段，按类型判定更安全。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
@Component
public class AiTransientFailureClassifier {

    /**
     * 原因链最大检查深度，防止异常自引用或超长包装链导致死循环。
     */
    private static final int MAX_CAUSE_DEPTH = 6;

    /**
     * 判断一次模型调用失败是否值得在同一跳内重试。
     *
     * @param failure 调用抛出的异常，可为空
     * @return true 表示连接、超时、限流或服务端错误等瞬时失败；false 表示确定性失败
     */
    public boolean isTransient(Throwable failure) {
        if (failure == null) {
            return false;
        }
        boolean transientSeen = false;
        Throwable current = failure;
        int depth = 0;
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            depth++;
            // 明确的非瞬时异常优先级最高，即使外层是瞬时包装也不再重试。
            if (current instanceof NonTransientAiException) {
                return false;
            }
            if (current instanceof TransientAiException) {
                transientSeen = true;
            } else if (current instanceof OpenAIRetryableException
                    || current instanceof OpenAIIoException
                    || current instanceof RateLimitException
                    || current instanceof InternalServerException) {
                // OpenAI SDK 已把限流与服务端错误归为可重试类型，直接采信。
                transientSeen = true;
            } else if (current instanceof OpenAIServiceException serviceException) {
                if (!isTransientStatus(serviceException.statusCode())) {
                    return false;
                }
                transientSeen = true;
            } else if (current instanceof HttpClientErrorException clientError) {
                if (!isTransientStatus(clientError.getStatusCode().value())) {
                    return false;
                }
                transientSeen = true;
            } else if (current instanceof HttpServerErrorException
                    || current instanceof ResourceAccessException
                    || current instanceof SocketTimeoutException
                    || current instanceof SocketException
                    || current instanceof HttpTimeoutException) {
                transientSeen = true;
            } else if (current instanceof IllegalArgumentException) {
                // 参数或配置错误：同一请求重试不会改变结果。
                return false;
            }
            current = current.getCause();
        }
        return transientSeen;
    }

    /**
     * 判断 HTTP 状态码是否属于可重试范围。
     *
     * <p>408 请求超时、409 并发冲突、429 限流与 5xx 服务端错误可重试；其余 4xx
     * 都是请求本身的问题。这里只覆盖提供方返回的状态码，不涉及本项目业务错误码。</p>
     *
     * @param statusCode HTTP 状态码
     * @return 是否可重试
     */
    private boolean isTransientStatus(int statusCode) {
        return statusCode == 408 || statusCode == 409 || statusCode == 429 || statusCode >= 500;
    }
}
