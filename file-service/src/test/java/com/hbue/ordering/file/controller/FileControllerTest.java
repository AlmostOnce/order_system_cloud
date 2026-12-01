package com.hbue.ordering.file.controller;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.file.model.FileContent;
import com.hbue.ordering.file.service.FileStorageService;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.Jwt;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 文件内容接口测试。
 *
 * <p>覆盖内容读取的三条边界：禁止内联的组（文档）未登录必须 401；同一文档登录后返回
 * 附件下载且禁止中间缓存；内联组（图片）保持匿名且允许公共缓存。另验证文件名中的
 * 引号与换行不会注入响应头。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
class FileControllerTest {

    /**
     * 文件键，取值形态与真实键一致。
     */
    private static final String FILE_KEY = "abcdef0123456789abcdef0123456789";

    /**
     * 内容字节数。
     */
    private static final long CONTENT_LENGTH = 3L;

    /**
     * 文档组内容未登录时必须拒绝：文件键外流不应等于凭证外流。
     */
    @Test
    void documentContentRequiresAuthentication() {
        FileStorageService service = mock(FileStorageService.class);
        when(service.loadContent(FILE_KEY)).thenReturn(content("application/pdf", "凭证.pdf", false));
        FileController controller = new FileController(service);

        BusinessException error = assertThrows(BusinessException.class,
                () -> controller.loadContent(null, FILE_KEY));

        assertEquals(CommonErrorCode.UNAUTHORIZED, error.getErrorCode());
    }

    /**
     * 已登录请求文档时返回附件下载，且不允许任何中间缓存留存副本。
     */
    @Test
    void documentContentIsAttachmentAndNotCacheable() {
        FileStorageService service = mock(FileStorageService.class);
        when(service.loadContent(FILE_KEY)).thenReturn(content("application/pdf", "凭证.pdf", false));
        FileController controller = new FileController(service);

        ResponseEntity<Resource> response = controller.loadContent(jwt(), FILE_KEY);
        HttpHeaders headers = response.getHeaders();

        assertEquals(200, response.getStatusCode().value());
        assertEquals("attachment", headers.getContentDisposition().getType());
        // 私有凭证不能进公共缓存，否则逻辑删除后仍能通过缓存取到。
        assertTrue(headers.getCacheControl().contains("no-store"), headers.getCacheControl());
        assertTrue(headers.getCacheControl().contains("private"), headers.getCacheControl());
        assertEquals(CONTENT_LENGTH, headers.getContentLength());
        // 中文文件名必须编码，否则部分客户端会解析成乱码。
        assertTrue(headers.getContentDisposition().toString().contains("UTF-8"),
                headers.getContentDisposition().toString());
        assertEquals("application/pdf", headers.getContentType().toString());
    }

    /**
     * 图片保持匿名可取且允许公共缓存，前端 {@code <img>} 才能直接引用。
     */
    @Test
    void imageContentStaysAnonymousAndCacheable() {
        FileStorageService service = mock(FileStorageService.class);
        when(service.loadContent(FILE_KEY)).thenReturn(content("image/png", "avatar.png", true));
        FileController controller = new FileController(service);

        ResponseEntity<Resource> response = controller.loadContent(null, FILE_KEY);
        HttpHeaders headers = response.getHeaders();

        assertEquals(200, response.getStatusCode().value());
        assertEquals("inline", headers.getContentDisposition().getType());
        assertTrue(headers.getCacheControl().contains("public"), headers.getCacheControl());
        assertTrue(headers.getCacheControl().contains("max-age=3600"), headers.getCacheControl());
        assertEquals(CONTENT_LENGTH, headers.getContentLength());
    }

    /**
     * 文件名里的引号与换行不能进入响应头，否则可构造响应头注入。
     */
    @Test
    void fileNameWithQuotesAndNewlinesIsSanitized() {
        FileStorageService service = mock(FileStorageService.class);
        when(service.loadContent(FILE_KEY))
                .thenReturn(content("application/pdf", "凭\"证\r\nX-Injected: 1.pdf", false));
        FileController controller = new FileController(service);

        String disposition = controller.loadContent(jwt(), FILE_KEY)
                .getHeaders().getContentDisposition().toString();

        // 换行是响应头注入的关键，引号会提前闭合 filename 参数。
        assertFalse(disposition.contains("\r"), disposition);
        assertFalse(disposition.contains("\n"), disposition);
    }

    /**
     * 长度为 0 时不能写 Content-Length: 0，否则客户端会认为实体为空而丢掉内容。
     */
    @Test
    void unknownLengthDoesNotTruncateResponse() {
        FileStorageService service = mock(FileStorageService.class);
        when(service.loadContent(FILE_KEY)).thenReturn(
                new FileContent(new ByteArrayInputStream(new byte[]{1, 2, 3}),
                        "image/png", "avatar.png", 0L, true));
        FileController controller = new FileController(service);

        HttpHeaders headers = controller.loadContent(null, FILE_KEY).getHeaders();

        // -1 表示未设置该头，交给容器分块传输。
        assertEquals(-1L, headers.getContentLength());
    }

    /**
     * 构造内容载体。
     *
     * @param contentType MIME 类型
     * @param fileName    原始文件名
     * @param inline      是否允许内联
     * @return 内容载体
     */
    private FileContent content(String contentType, String fileName, boolean inline) {
        return new FileContent(new ByteArrayInputStream(new byte[]{1, 2, 3}),
                contentType, fileName, CONTENT_LENGTH, inline);
    }

    /**
     * 构造已认证的 JWT。
     *
     * @return 携带 sub 与 roles 的令牌
     */
    private Jwt jwt() {
        Instant now = Instant.now();
        return Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject("1")
                .claim("roles", List.of("CUSTOMER"))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(600))
                .build();
    }
}
