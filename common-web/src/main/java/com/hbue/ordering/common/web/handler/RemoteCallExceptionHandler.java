package com.hbue.ordering.common.web.handler;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.response.ApiResponse;
import feign.FeignException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 远程调用失败兜底处理器。
 *
 * <p>本类处理「降级链路之外的最后一层」：某个 Feign 客户端没有配置
 * {@code FallbackFactory}，或其所在服务未开启 {@code feign.sentinel.enabled}
 * 时，下游故障会以 {@link FeignException} 形式直接冒泡到 MVC 层。
 * 若不加处理，它会被 {@link GlobalExceptionHandler#handleException(Exception)}
 * 兜成 {@code COMMON_500}「系统内部异常」——对调用方来说，
 * 「商品服务超时」和「本服务代码写错了」变成同一个错误，无法判断该不该重试。</p>
 *
 * <p>因此这里统一按 HTTP 语义分流：5xx、连接失败、超时一律 {@code COMMON_503}，
 * 提示调用方稍后重试；4xx 说明 {@code RemoteErrorDecoder} 未生效（例如某个
 * 服务自定义了 ErrorDecoder），此时按状态码保留「不存在 / 冲突 / 无权限」的
 * 原语义，避免把顾客可以自行处理的问题说成系统故障。</p>
 *
 * <p>使用 {@link ConditionalOnClass} 而不是直接依赖：{@code common-web} 以
 * {@code provided} 方式引入 openfeign，个别不发起远程调用的服务（如审计、文件）
 * 运行期没有 Feign 类，本类必须整体跳过注册，否则启动即失败。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnClass(name = "feign.FeignException")
public class RemoteCallExceptionHandler {

    /**
     * 当前类的日志对象。
     */
    private static final Logger log =
            LoggerFactory.getLogger(RemoteCallExceptionHandler.class);

    /**
     * 依赖服务故障的统一提示。
     */
    private static final String DEPENDENCY_UNAVAILABLE_MESSAGE =
            "依赖服务暂时不可用，请稍后重试";

    /**
     * 处理未被降级工厂接住的远程调用异常。
     *
     * @param exception Feign 调用失败异常
     * @return 按失败性质映射的错误响应
     */
    @ExceptionHandler(FeignException.class)
    public ResponseEntity<ApiResponse<Void>> handleFeignException(
            FeignException exception) {

        // Feign 在连接失败、读超时等传输层故障下返回 -1，此时没有可用的 HTTP 状态。
        int remoteStatus = exception.status();

        // 5xx、超时、连接拒绝都归为依赖不可用；4xx 保留原始语义。
        boolean rejectedByDownstream = remoteStatus >= 400 && remoteStatus < 500;

        // 只记录状态与方法，不记录异常消息：Feign 的 message 含完整 URL 与响应体，
        // 可能带出用户订单号等业务数据。
        if (rejectedByDownstream) {
            log.warn("下游服务拒绝了本次调用：status={}，method={}",
                    remoteStatus, requestMethod(exception));
        } else {
            log.warn("下游服务调用失败：status={}，method={}",
                    remoteStatus, requestMethod(exception));
        }

        // 4xx 用对应的通用码，其余统一 503。
        CommonErrorCode errorCode = rejectedByDownstream
                ? mapClientError(remoteStatus)
                : CommonErrorCode.SERVICE_UNAVAILABLE;

        // 4xx 的默认提示已足够具体；5xx 需要明确告知「是依赖方的问题」。
        ApiResponse<Void> response = rejectedByDownstream
                ? ApiResponse.failure(errorCode)
                : ApiResponse.failure(errorCode, DEPENDENCY_UNAVAILABLE_MESSAGE);

        return ResponseEntity.status(errorCode.httpStatus()).body(response);
    }

    /**
     * 把下游 4xx 状态映射为对应的通用错误码。
     *
     * <p>401 保持 401 而不是 503：调用方据此触发重新登录，若降级成 503
     * 会让前端一直提示「稍后重试」而不去刷新令牌。</p>
     *
     * @param remoteStatus 下游返回的 4xx 状态
     * @return 对应的通用错误码
     */
    private CommonErrorCode mapClientError(int remoteStatus) {
        return switch (remoteStatus) {
            case 401 -> CommonErrorCode.UNAUTHORIZED;
            case 403 -> CommonErrorCode.FORBIDDEN;
            case 404 -> CommonErrorCode.NOT_FOUND;
            case 409 -> CommonErrorCode.CONFLICT;
            case 429 -> CommonErrorCode.TOO_MANY_REQUESTS;
            default -> CommonErrorCode.BAD_REQUEST;
        };
    }

    /**
     * 提取 Feign 异常的请求方法，供日志定位是哪个调用出问题。
     *
     * @param exception Feign 调用失败异常
     * @return 请求方法；无法获取时返回 {@code unknown}
     */
    private String requestMethod(FeignException exception) {
        // request() 在连接尚未建立时可能为空，不能直接解引用。
        if (exception.request() == null
                || exception.request().httpMethod() == null) {
            return "unknown";
        }
        return exception.request().httpMethod().name();
    }
}
