package com.hbue.ordering.common.core.error;

/**
 * 由远程服务返回并在本地原样重现的错误码。
 *
 * <p>服务间通过 Feign 调用时，下游的业务失败会以 {@code ApiResponse} 的形式返回。
 * 如果上游把下游的码改写成自己的 {@code COMMON_4xx}，调用方就无法区分
 * 「库存不足」和「订单已取消」这类必须分别处理的业务原因。本类型存在的意义是：
 * 在不解引用下游枚举的前提下，把下游的码值、提示和 HTTP 状态完整带到上游。</p>
 *
 * <p>使用约束：</p>
 * <ul>
 *   <li>由 {@code RemoteErrorDecoder} 解析下游 4xx 响应时创建；调用方拿到的是
 *       {@code ApiResponse}（内接口 200 + 业务码）而非 Feign 异常时，也可在透传点自行构造；</li>
 *   <li>码值不做任何改写，上游与下游看到的 {@link #code()} 完全一致；</li>
 *   <li>不得用它表达本服务自己的业务规则，那应当落到本域枚举里；</li>
 *   <li>不实现 {@code equals}/{@code hashCode}，它是过路载体，不应作为集合键或缓存键。</li>
 * </ul>
 *
 * @author order-system
 * @date 2026-12-01
 */
public final class RemoteErrorCode implements ErrorCode {

    /**
     * 下游未提供提示时使用的兜底文案。
     */
    private static final String DEFAULT_MESSAGE = "下游服务拒绝了本次请求";

    /**
     * 下游返回的原始错误码，例如 {@code STOCK_409_01}。
     */
    private final String code;

    /**
     * 下游返回的原始提示；为空时使用兜底文案。
     */
    private final String message;

    /**
     * 下游响应的真实 HTTP 状态码，用于上游对外响应时保持同样的状态语义。
     */
    private final int httpStatus;

    /**
     * 创建远程错误码。
     *
     * @param code       下游错误码，不可为空白
     * @param message    下游提示，可为空白
     * @param httpStatus 下游 HTTP 状态码
     * @throws IllegalArgumentException 当错误码为空白时抛出
     */
    private RemoteErrorCode(String code, String message, int httpStatus) {
        if (code == null || code.isBlank()) {
            // 没有码的「业务失败」无法被调用方分支处理，属于解码方的实现错误。
            throw new IllegalArgumentException("远程错误码不能为空");
        }
        this.code = code;
        this.message = (message == null || message.isBlank()) ? DEFAULT_MESSAGE : message;
        this.httpStatus = httpStatus;
    }

    /**
     * 由下游响应创建远程错误码。
     *
     * @param code       下游错误码
     * @param message    下游提示
     * @param httpStatus 下游 HTTP 状态码
     * @return 远程错误码实例
     */
    public static RemoteErrorCode of(String code, String message, int httpStatus) {
        return new RemoteErrorCode(code, message, httpStatus);
    }

    /**
     * 从「域_状态_序号」格式的码值中取出 HTTP 状态。
     *
     * <p>内接口以 200 返回业务码时，真实状态只存在于码值里（如 {@code USER_409_10}）。
     * 不解析就只能在本地猜一个：把 409 猜成 400 会让前端提示「请求参数有误」，
     * 把 503 猜成 409 则会让学生反复重试一个服务故障。</p>
     *
     * @param code         下游错误码
     * @param defaultValue 码值不符合约定时使用的状态
     * @return 码值中的状态段，或 {@code defaultValue}
     */
    public static int statusOf(String code, int defaultValue) {
        if (code == null) {
            return defaultValue;
        }
        String[] segments = code.split("_");
        if (segments.length < 2) {
            return defaultValue;
        }
        try {
            int status = Integer.parseInt(segments[1]);
            return (status >= 400 && status <= 599) ? status : defaultValue;
        } catch (NumberFormatException ignored) {
            // 码值不遵循约定时退回调用方指定的默认语义，不因解析失败丢掉业务失败本身。
            return defaultValue;
        }
    }

    /**
     * 获取下游原始错误码。
     *
     * @return 错误码字符串
     */
    @Override
    public String code() {
        return code;
    }

    /**
     * 获取下游原始提示。
     *
     * @return 提示信息
     */
    @Override
    public String message() {
        return message;
    }

    /**
     * 获取下游原始 HTTP 状态码。
     *
     * @return HTTP 状态码
     */
    @Override
    public int httpStatus() {
        return httpStatus;
    }

    /**
     * 返回便于排障的描述，不含请求内容等敏感信息。
     *
     * @return 形如 {@code RemoteErrorCode[STOCK_409_01/409]} 的文本
     */
    @Override
    public String toString() {
        return "RemoteErrorCode[" + code + "/" + httpStatus + "]";
    }
}
