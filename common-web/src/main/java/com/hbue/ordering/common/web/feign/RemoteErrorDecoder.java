package com.hbue.ordering.common.web.feign;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hbue.ordering.common.core.error.RemoteErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import feign.Response;
import feign.codec.ErrorDecoder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 服务间调用的统一错误解码器。
 *
 * <p>默认的 {@link ErrorDecoder.Default} 会把任何非 2xx 响应都包装成
 * {@link feign.FeignException}，调用方只能看到「HTTP 409」而丢掉业务码与业务文案。
 * 本解码器在 4xx 且响应体可解析为统一响应包时，改写为携带
 * {@link RemoteErrorCode} 的 {@link BusinessException}，让调用方能拿到下游的原始码值。</p>
 *
 * <p>三条硬性边界，缺一不可：</p>
 * <ol>
 *   <li><b>只处理 4xx</b>：5xx 是基础设施故障而非业务拒绝，必须保留 FeignException，
 *       由各客户端的 fallbackFactory 继续表达「服务暂不可用」。若把 5xx 也转成业务异常，
 *       数据库宕机、线程池打满这类故障会被伪装成用户操作错误，误导排查方向。</li>
 *   <li><b>解析失败必须退回默认解码</b>：网关或中间件可能返回 HTML 错误页、空响应体，
 *       这类响应不携带业务语义，不能构造业务异常。</li>
 *   <li><b>不改写码值</b>：下游给什么就带什么，上游不得替换成自己的通用码，
 *       否则调用方依然无法区分具体原因。</li>
 * </ol>
 *
 * <p>与 Sentinel 的关系：开启 {@code feign.sentinel.enabled} 的服务里，
 * {@code SentinelInvocationHandler} 会捕获包括本解码器抛出的业务异常在内的所有
 * {@link Throwable} 并转交 fallbackFactory。因此各 fallbackFactory 必须在降级前
 * 先判断 {@link BusinessException} 并原样抛出，否则本次解码成果会被降级逻辑吞掉。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
public class RemoteErrorDecoder implements ErrorDecoder {

    /**
     * 日志对象；只在响应体解析失败时输出告警，避免正常业务拒绝刷日志。
     */
    private static final Logger log = LoggerFactory.getLogger(RemoteErrorDecoder.class);

    /**
     * 客户端错误区间下界。
     */
    private static final int CLIENT_ERROR_MIN = 400;

    /**
     * 客户端错误区间上界。
     */
    private static final int CLIENT_ERROR_MAX = 499;

    /**
     * JSON 字段名：错误码。
     */
    private static final String FIELD_CODE = "code";

    /**
     * JSON 字段名：提示信息。
     */
    private static final String FIELD_MESSAGE = "message";

    /**
     * 统一响应体解析器。
     */
    private final ObjectMapper objectMapper;

    /**
     * 默认解码器，用于 5xx 与不可解析响应体的兜底。
     */
    private final ErrorDecoder fallbackDecoder = new ErrorDecoder.Default();

    /**
     * 创建远程错误解码器。
     *
     * @param objectMapper 统一响应体解析器，由调用方注入以复用全局 Jackson 配置
     */
    public RemoteErrorDecoder(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 解码下游失败响应。
     *
     * @param methodKey 被调用的 Feign 方法标识，用于日志定位
     * @param response  下游响应
     * @return 携带下游业务码的业务异常；非 4xx 或响应体不可解析时返回默认解码结果
     */
    @Override
    public Exception decode(String methodKey, Response response) {
        int status = response.status();

        // 5xx 与 3xx 不承载业务语义，交回默认解码器，保持 FeignException 供降级逻辑识别。
        if (status < CLIENT_ERROR_MIN || status > CLIENT_ERROR_MAX) {
            return fallbackDecoder.decode(methodKey, response);
        }

        RemoteErrorCode remoteCode = readRemoteCode(methodKey, response, status);
        if (remoteCode == null) {
            // 响应体不是统一响应包（如网关 HTML 错误页），按原状态码解码。
            return fallbackDecoder.decode(methodKey, response);
        }

        // 原样携带下游的码、提示与状态，供上游按码分支或直接展示。
        return new BusinessException(remoteCode);
    }

    /**
     * 从响应体读取下游错误码。
     *
     * @param methodKey 被调用的 Feign 方法标识
     * @param response  下游响应
     * @param status    HTTP 状态码
     * @return 远程错误码；响应体为空、非 JSON 或缺少 code 字段时返回 null
     */
    private RemoteErrorCode readRemoteCode(String methodKey, Response response, int status) {
        if (response.body() == null) {
            return null;
        }

        try (InputStream bodyStream = response.body().asInputStream()) {
            String body = new String(bodyStream.readAllBytes(), StandardCharsets.UTF_8);
            if (body.isBlank()) {
                return null;
            }

            // 用树模型解析而非绑定 ApiResponse：统一响应包字段为 final，
            // 且此处只关心 code 与 message 两个字段，树模型更宽容也更省事。
            JsonNode root = objectMapper.readTree(body);
            String code = root.path(FIELD_CODE).asText("");
            if (code.isBlank()) {
                // 没有业务码说明该响应不是本平台服务产生的，不能伪造成业务失败。
                return null;
            }

            return RemoteErrorCode.of(code, root.path(FIELD_MESSAGE).asText(""), status);
        } catch (Exception parseException) {
            // 解析失败不阻断调用链，退回默认解码；记录方法名与状态即可定位，不打印响应体。
            log.warn("解析下游失败响应体失败，按默认解码处理：method={}, status={}, reason={}",
                    methodKey, status, parseException.getMessage());
            return null;
        }
    }
}
