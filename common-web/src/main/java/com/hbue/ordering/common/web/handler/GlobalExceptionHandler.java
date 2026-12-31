package com.hbue.ordering.common.web.handler;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.error.ErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/**
 * 全局异常处理器。
 *
 * <p>统一捕获业务异常、参数校验异常和未知异常，
 * 将异常转换成统一的 HTTP 响应格式。</p>
 *
 * <p>业务代码中只需要抛出 BusinessException，
 * 不需要在每个 Controller 中重复拼装错误响应。</p>
 *
 * <p>该处理器面向 Spring MVC/Servlet 服务；Gateway 使用 WebFlux，
 * 其认证与授权失败由 Gateway 自己的响应式安全处理器处理，不经过本类。</p>
 *
 * @author order-system
 * @date 2026-10-14
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 当前类的日志对象。
     */
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /**
     * 处理业务异常。
     *
     * @param exception 业务异常
     * @return 统一错误响应
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> handleBusinessException(
            BusinessException exception) {

        // 获取业务异常携带的错误码。
        ErrorCode errorCode = exception.getErrorCode();

        // 优先使用异常中携带的详细信息。
        String message = exception.getMessage();

        // 业务异常属于可预期异常，使用 warn 级别记录。
        log.warn(
                "业务异常，code={}, message={}",
                errorCode.code(),
                message
        );

        // 根据错误码转换为对应的 HTTP 状态码。
        HttpStatus httpStatus = resolveHttpStatus(errorCode);

        // 构造统一的失败响应。
        ApiResponse<Void> response = ApiResponse.failure(errorCode, message);

        // 返回正确的 HTTP 状态和响应体。
        return ResponseEntity.status(httpStatus).body(response);
    }

    /**
     * 处理请求对象参数校验异常。
     *
     * <p>该异常通常由 Controller 方法参数上的 @Valid 触发。</p>
     *
     * @param exception 参数校验异常
     * @return 参数错误响应
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodArgumentNotValidException(
            MethodArgumentNotValidException exception) {

        // 获取第一条字段校验错误，避免一次返回过多内部信息。
        String message = exception.getBindingResult()
                .getFieldErrors()
                .stream()
                .findFirst()
                .map(fieldError -> fieldError.getField() + ": " + fieldError.getDefaultMessage())
                .orElse(CommonErrorCode.BAD_REQUEST.message());

        // 参数错误属于客户端请求问题，记录 warn 日志即可。
        log.warn("请求参数校验失败，message={}", message);

        // 构造参数错误响应。
        ApiResponse<Void> response = ApiResponse.failure(
                CommonErrorCode.BAD_REQUEST,
                message
        );

        // 返回 HTTP 400。
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
    }

    /**
     * 处理方法参数约束校验异常。
     *
     * <p>该异常通常由 @RequestParam、@PathVariable 等参数上的校验注解触发。</p>
     *
     * @param exception 参数约束异常
     * @return 参数错误响应
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleConstraintViolationException(
            ConstraintViolationException exception) {

        // 获取第一条约束校验错误。
        String message = exception.getConstraintViolations()
                .stream()
                .findFirst()
                .map(violation -> violation.getPropertyPath() + ": " + violation.getMessage())
                .orElse(CommonErrorCode.BAD_REQUEST.message());

        // 参数校验失败属于客户端问题，记录 warn 日志。
        log.warn("请求参数约束校验失败，message={}", message);

        // 构造参数错误响应。
        ApiResponse<Void> response = ApiResponse.failure(
                CommonErrorCode.BAD_REQUEST,
                message
        );

        // 返回 HTTP 400。
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
    }

    /**
     * 处理上传文件超过容器上限的异常。
     *
     * <p>容器层（{@code spring.servlet.multipart.max-file-size}）在任何业务代码之前拦截，
     * 抛出的是 {@link MaxUploadSizeExceededException}。若不单独处理，它会落到
     * {@link #handleException(Exception)} 被报成 500「系统异常」，上传方无法区分
     * 「文件太大」与「服务坏了」。分级大小限制在业务层，这里只负责容器兜底那一层。</p>
     *
     * @param exception 上传超限异常
     * @return 参数错误响应
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleMaxUploadSizeExceeded(
            MaxUploadSizeExceededException exception) {

        // 超限属于客户端可修正的问题，只记录简要信息，不打印堆栈。
        log.warn("上传文件超过容器大小限制：{}", exception.getMessage());

        // 返回 400 与可读文案，避免被兜底成 500。
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(
                ApiResponse.failure(CommonErrorCode.BAD_REQUEST, "上传文件超过大小限制"));
    }

    /**
     * 处理请求体缺失或 JSON 格式错误。
     *
     * <p>这类异常由客户端提交的请求内容导致，不能按系统内部错误返回。</p>
     *
     * @param exception 请求体读取异常
     * @return 参数错误响应
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleHttpMessageNotReadableException(
            HttpMessageNotReadableException exception) {

        // 请求体缺失或格式错误属于客户端请求问题，只记录简要警告。
        log.warn("请求体缺失或格式错误");

        // 使用统一参数错误码构造响应。
        ApiResponse<Void> response = ApiResponse.failure(
                CommonErrorCode.BAD_REQUEST
        );

        // 返回 HTTP 400，避免将客户端错误误报为系统内部异常。
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
    }

    /**
     * 处理路径或查询参数无法转换为声明类型的异常。
     *
     * <p>例如将窗口 ID 填为字母属于请求错误，不应进入未知异常处理并返回 500。</p>
     *
     * @param exception MVC 参数类型转换失败信息
     * @return HTTP 400 与统一参数错误响应
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleArgumentTypeMismatch(
            MethodArgumentTypeMismatchException exception) {
        // 仅记录参数名，不把客户端输入或底层转换异常内容返回给调用方。
        log.warn("请求参数类型错误，parameter={}", exception.getName());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(
                ApiResponse.failure(CommonErrorCode.BAD_REQUEST, "路径或查询参数格式错误"));
    }

    /**
     * 处理 HTTP 方法不支持的请求。
     *
     * <p>路径存在但控制器未声明该写方法时（如对只读管理端支付查询接口发 POST），
     * Spring MVC 抛出 {@link HttpRequestMethodNotSupportedException}。该异常属于客户端
     * 请求错误，若落入兜底分支会返回 500 并打印 ERROR 堆栈，既误导排查也掩盖「只读接口
     * 未暴露写入口」的事实，因此在这里明确映射为 405。</p>
     *
     * @param exception 方法不支持异常
     * @return HTTP 405 与统一错误响应
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException exception) {
        // 只记录请求方法与路径模式，不打印堆栈，避免正常的越权探测刷满 ERROR 日志。
        log.warn("请求方法不支持，method={}, message={}", exception.getMethod(), exception.getMessage());
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).body(
                ApiResponse.failure(CommonErrorCode.METHOD_NOT_ALLOWED));
    }

    /**
     * 处理未被明确处理的系统异常。
     *
     * <p>不能将异常堆栈直接返回给前端，
     * 但必须在服务端日志中记录完整堆栈，便于排查问题。</p>
     *
     * @param exception 未知异常
     * @return 系统错误响应
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleException(Exception exception) {

        // 记录完整异常堆栈，但不将堆栈返回给客户端。
        log.error("系统发生未处理异常", exception);

        // 构造统一系统错误响应。
        ApiResponse<Void> response = ApiResponse.failure(
                CommonErrorCode.INTERNAL_ERROR
        );

        // 返回 HTTP 500。
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(response);
    }

    /**
     * 处理方法级鉴权拒绝异常。
     *
     * <p>过滤链上的鉴权失败由各服务的 AccessDeniedHandler 处理；方法级
     * {@code @PreAuthorize} 未通过时抛出的是 AccessDeniedException，
     * 它会进入 MVC 异常处理链，必须在这里转换成 403，否则会被兜底成 500。</p>
     *
     * @param exception 鉴权拒绝异常
     * @return 无权限响应
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Void>> handleAccessDeniedException(
            AccessDeniedException exception) {

        // 鉴权失败属于可预期结果，只记录 warn 且不打印堆栈。
        log.warn("方法级鉴权未通过，拒绝访问：{}", exception.getMessage());

        // 构造无权限响应。
        ApiResponse<Void> response = ApiResponse.failure(
                CommonErrorCode.FORBIDDEN
        );

        // 返回 HTTP 403。
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(response);
    }

    /**
     * 将业务错误码转换为 HTTP 状态码。
     *
     * <p>状态由错误码自身声明（{@link ErrorCode#httpStatus()}），本方法不再维护
     * 码值与状态的对应表。这样新增通用码或业务码（如 {@code STOCK_409_01}、
     * 以及跨服务透传的 {@code RemoteErrorCode}）都能自动得到正确状态，
     * 不会因为没有在这里补一条 if 就退化成 500。</p>
     *
     * @param errorCode 业务错误码
     * @return 对应的 HTTP 状态码
     */
    private HttpStatus resolveHttpStatus(ErrorCode errorCode) {
        int status = errorCode.httpStatus();

        // 用 resolve 而非 valueOf：后者对 499 这类非标准但真实存在的状态码会抛
        // IllegalArgumentException，而下游服务完全可能返回这种状态。
        HttpStatus resolved = HttpStatus.resolve(status);
        if (resolved != null && resolved.isError()) {
            return resolved;
        }

        // 走到这里说明错误码声明了非法状态（0、200 或未声明等），属于实现遗漏。
        // 按系统错误处理并告警，不伪装成 4xx——否则代码缺陷会被显示成用户操作错误。
        log.error("错误码 {} 未声明合法 httpStatus({})，按 500 处理", errorCode.code(), status);
        return HttpStatus.INTERNAL_SERVER_ERROR;
    }
}
