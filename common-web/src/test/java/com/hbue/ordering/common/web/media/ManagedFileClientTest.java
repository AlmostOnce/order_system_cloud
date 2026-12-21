package com.hbue.ordering.common.web.media;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用真实 HTTP 边界验证类型组校验，避免 mock 掉 JSON 字段后掩盖契约不一致。
 *
 * <p>重点覆盖阶段 3 新增的判定：文件服务回传的 {@code fileGroup} 必须落在调用方声明的组内，
 * 回传缺失或无法识别时一律拒绝而不是放行。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
class ManagedFileClientTest {

    /**
     * 合法的 32 位文件键。
     */
    private static final String KEY = "0123456789abcdef0123456789abcdef";

    /**
     * 测试用 HTTP 服务。
     */
    private HttpServer server;

    /**
     * 已发生的请求次数，用于验证「不必要不发请求」。
     */
    private final AtomicInteger requests = new AtomicInteger();

    /**
     * 停止测试服务。
     */
    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    /**
     * 启动返回固定元数据的文件服务。
     *
     * @param data   响应体中的 data 片段
     * @param status HTTP 状态码
     * @return 指向该服务的客户端
     * @throws Exception 端口绑定失败
     */
    private ManagedFileClient client(String data, int status) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/files/" + KEY, exchange -> {
            requests.incrementAndGet();
            assertEquals("internal-test", exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            byte[] body = ("{\"code\":\"COMMON_000\",\"data\":" + data + "}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return new ManagedFileClient("http://127.0.0.1:" + server.getAddress().getPort(), "internal-test", 30000);
    }

    /**
     * 拼出一条文件元数据。
     *
     * @param uploader    上传者 ID
     * @param bizType     业务类型
     * @param ref         业务引用
     * @param contentType MIME 类型
     * @param group       类型组；null 表示响应里不带该字段
     * @return JSON 片段
     */
    private String meta(long uploader, String bizType, Object ref, String contentType, String group) {
        return "{\"fileKey\":\"" + KEY + "\",\"uploaderId\":" + uploader
                + ",\"bizType\":\"" + bizType + "\",\"bizRef\":" + ref
                + ",\"contentType\":\"" + contentType + "\""
                + (group == null ? "" : ",\"fileGroup\":\"" + group + "\"") + "}";
    }

    /**
     * 组匹配时放行并回传规整后的键。
     *
     * @throws Exception 启动测试服务失败
     */
    @Test
    void shouldAcceptFileWithinDeclaredGroup() throws Exception {
        var client = client(meta(7, "SUPPORT_IMAGE", null, "image/png", "IMAGE"), 200);
        assertEquals(KEY, client.requireFileKey(KEY, 7L, "SUPPORT_IMAGE", null, FileGroup.IMAGE));
        assertEquals(1, requests.get());
    }

    /**
     * 文档组的键不能被当成图片使用，这是阶段 3 的核心验收点。
     *
     * @throws Exception 启动测试服务失败
     */
    @Test
    void shouldRejectDocumentWhenCallerOnlyAcceptsImage() throws Exception {
        var client = client(meta(7, "TICKET_ATTACHMENT", 88L, "application/pdf", "DOCUMENT"), 200);
        var exception = assertThrows(BusinessException.class,
                () -> client.requireFileKey(KEY, 7L, "TICKET_ATTACHMENT", 88L, FileGroup.IMAGE));
        assertEquals(CommonErrorCode.BAD_REQUEST, exception.getErrorCode());
        assertTrue(exception.getMessage().contains("图片"), "提示应说明只接受图片：" + exception.getMessage());
    }

    /**
     * 声明接受多个组时，命中其中任意一个即可。
     *
     * @throws Exception 启动测试服务失败
     */
    @Test
    void shouldAcceptWhenFileMatchesAnyDeclaredGroup() throws Exception {
        var client = client(meta(7, "TICKET_ATTACHMENT", null, "application/pdf", "DOCUMENT"), 200);
        assertEquals(KEY, client.requireFileKey(KEY, 7L, "TICKET_ATTACHMENT", null,
                FileGroup.IMAGE, FileGroup.DOCUMENT));
    }

    /**
     * 文件服务未回传类型组时不能猜着放行，否则旧版本文件服务等于取消了这道门。
     *
     * @throws Exception 启动测试服务失败
     */
    @Test
    void shouldRejectWhenFileGroupIsMissing() throws Exception {
        var client = client(meta(7, "USER_AVATAR", null, "image/png", null), 200);
        var exception = assertThrows(BusinessException.class,
                () -> client.requireFileKey(KEY, 7L, "USER_AVATAR", null, FileGroup.IMAGE));
        assertEquals(CommonErrorCode.SERVICE_UNAVAILABLE, exception.getErrorCode());
    }

    /**
     * 无法识别的组名说明契约被改坏，同样拒绝。
     *
     * @throws Exception 启动测试服务失败
     */
    @Test
    void shouldRejectUnknownFileGroup() throws Exception {
        var client = client(meta(7, "USER_AVATAR", null, "image/png", "AUDIO"), 200);
        assertThrows(BusinessException.class,
                () -> client.requireFileKey(KEY, 7L, "USER_AVATAR", null, FileGroup.IMAGE));
    }

    /**
     * 组名匹配但 MIME 不是图片，说明策略配置把非图片登记进了图片组，仍要拒绝。
     *
     * @throws Exception 启动测试服务失败
     */
    @Test
    void shouldRejectNonImageContentInsideImageGroup() throws Exception {
        var client = client(meta(7, "USER_AVATAR", null, "application/pdf", "IMAGE"), 200);
        var exception = assertThrows(BusinessException.class,
                () -> client.requireFileKey(KEY, 7L, "USER_AVATAR", null, FileGroup.IMAGE));
        assertEquals(CommonErrorCode.BAD_REQUEST, exception.getErrorCode());
    }

    /**
     * 他人上传的文件不能被引用。
     *
     * @throws Exception 启动测试服务失败
     */
    @Test
    void shouldRejectAnotherUploadersFile() throws Exception {
        var client = client(meta(8, "USER_AVATAR", null, "image/png", "IMAGE"), 200);
        var exception = assertThrows(BusinessException.class,
                () -> client.requireFileKey(KEY, 7L, "USER_AVATAR", null, FileGroup.IMAGE));
        assertEquals(CommonErrorCode.FORBIDDEN, exception.getErrorCode());
    }

    /**
     * 归属错误的判定优先于类型组，避免用别人的文档换一个更含糊的提示。
     *
     * @throws Exception 启动测试服务失败
     */
    @Test
    void shouldReportOwnershipBeforeGroupMismatch() throws Exception {
        var client = client(meta(8, "TICKET_ATTACHMENT", null, "application/pdf", "DOCUMENT"), 200);
        var exception = assertThrows(BusinessException.class,
                () -> client.requireFileKey(KEY, 7L, "TICKET_ATTACHMENT", null, FileGroup.IMAGE));
        assertEquals(CommonErrorCode.FORBIDDEN, exception.getErrorCode());
    }

    /**
     * 业务引用不一致时拒绝，即使上传人相同。
     *
     * @throws Exception 启动测试服务失败
     */
    @Test
    void shouldRejectWrongBizRefEvenWhenUploaderMatches() throws Exception {
        var client = client(meta(7, "TICKET_ATTACHMENT", 11L, "application/pdf", "DOCUMENT"), 200);
        assertThrows(BusinessException.class,
                () -> client.requireFileKey(KEY, 7L, "TICKET_ATTACHMENT", 12L, FileGroup.DOCUMENT));
    }

    /**
     * 未声明任何类型组属于调用方编码错误，不能退化成「什么都接受」。
     *
     * @throws Exception 启动测试服务失败
     */
    @Test
    void shouldRejectWhenCallerDeclaresNoGroup() throws Exception {
        var client = client("null", 200);
        var exception = assertThrows(BusinessException.class,
                () -> client.requireFileKey(KEY, 7L, "USER_AVATAR", null));
        assertEquals(CommonErrorCode.INTERNAL_ERROR, exception.getErrorCode());
        assertEquals(0, requests.get());
    }

    /**
     * 更新场景：省略保留旧值、空串清除、未变化不重复校验。
     *
     * @throws Exception 启动测试服务失败
     */
    @Test
    void shouldPreserveOrClearExistingKeyWithoutRequest() throws Exception {
        var client = client("null", 200);
        assertEquals(KEY, client.resolveUpdateKey(null, KEY, 99L, "PRODUCT_IMAGE", 12L, FileGroup.IMAGE));
        assertEquals(KEY, client.resolveUpdateKey(KEY.toUpperCase(), KEY, 99L, "PRODUCT_IMAGE", 12L));
        assertNull(client.resolveUpdateKey("", KEY, 99L, "PRODUCT_IMAGE", 12L, FileGroup.IMAGE));
        assertEquals(0, requests.get());
    }

    /**
     * 换了图就必须重新校验归属，不能信任客户端传上来的键。
     *
     * @throws Exception 启动测试服务失败
     */
    @Test
    void shouldVerifyChangedKeyRatherThanTrustCaller() throws Exception {
        var client = client(meta(8, "PRODUCT_IMAGE", 12L, "image/png", "IMAGE"), 200);
        assertThrows(BusinessException.class,
                () -> client.resolveUpdateKey(KEY, null, 7L, "PRODUCT_IMAGE", 12L, FileGroup.IMAGE));
        assertEquals(1, requests.get());
    }

    /**
     * 已删除的文件与从未存在同样处理。
     *
     * @throws Exception 启动测试服务失败
     */
    @Test
    void shouldRejectDeletedFile() throws Exception {
        var client = client("null", 404);
        var exception = assertThrows(BusinessException.class,
                () -> client.requireFileKey(KEY, 7L, "USER_AVATAR", null, FileGroup.IMAGE));
        assertEquals(CommonErrorCode.BAD_REQUEST, exception.getErrorCode());
    }

    /**
     * 非法键在发请求前就被拒绝，避免把路径片段拼进内部接口地址。
     *
     * @throws Exception 启动测试服务失败
     */
    @Test
    void shouldRejectPathInjectionBeforeRequest() throws Exception {
        var client = client("null", 200);
        assertThrows(BusinessException.class,
                () -> client.requireFileKey("../../users", 7L, "USER_AVATAR", null, FileGroup.IMAGE));
        assertEquals(0, requests.get());
    }
}
