package com.hbue.ordering.file.storage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 文件类型识别器单元测试。
 *
 * <p>覆盖已支持格式的魔数识别、伪装内容与空内容拒绝，以及扩展名到 MIME 的映射。
 * 识别只是第一步，是否允许上传由类型组策略决定，不在本类断言。</p>
 *
 * @author order-system
 * @date 2026-10-16
 */
public class FileTypeValidatorTest {

    /**
     * 被测校验器。
     */
    private final FileTypeValidator validator = new FileTypeValidator();

    /**
     * 验证 PNG 文件头能被识别为 png。
     */
    @Test
    public void shouldResolvePngExtension() {
        // PNG 魔数后接任意字节。
        byte[] content = {
                (byte) 0x89, (byte) 0x50, (byte) 0x4E, (byte) 0x47,
                (byte) 0x0D, (byte) 0x0A, (byte) 0x1A, (byte) 0x0A,
                (byte) 0x00, (byte) 0x00
        };

        // 期望识别为 png。
        assertEquals("png", validator.detect(content).ext());
        assertEquals("image/png", validator.detect(content).contentType());
    }

    /**
     * 验证 JPEG 文件头能被识别为 jpg。
     */
    @Test
    public void shouldResolveJpegExtension() {
        // JPEG 魔数后接任意字节。
        byte[] content = {
                (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0,
                (byte) 0x00, (byte) 0x10
        };

        // 期望识别为 jpg，MIME 为 image/jpeg。
        assertEquals("jpg", validator.detect(content).ext());
        assertEquals("image/jpeg", validator.detect(content).contentType());
    }

    /**
     * 验证 GIF 文件头能被识别为 gif。
     */
    @Test
    public void shouldResolveGifExtension() {
        // GIF 魔数 GIF8 后接版本字符。
        byte[] content = {
                (byte) 0x47, (byte) 0x49, (byte) 0x46, (byte) 0x38,
                (byte) 0x39, (byte) 0x61
        };

        // 期望识别为 gif。
        assertEquals("gif", validator.detect(content).ext());
    }

    /**
     * 验证 WEBP 文件头能被识别为 webp。
     */
    @Test
    public void shouldResolveWebpExtension() {
        // 前 4 字节 RIFF，第 8-11 字节 WEBP，中间为文件长度。
        byte[] content = {
                (byte) 0x52, (byte) 0x49, (byte) 0x46, (byte) 0x46,
                (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x00,
                (byte) 0x57, (byte) 0x45, (byte) 0x42, (byte) 0x50
        };

        // 期望识别为 webp。
        assertEquals("webp", validator.detect(content).ext());
    }

    /**
     * 只有 RIFF 头、缺少 WEBP 标识的内容不能被当成图片。
     *
     * <p>AVI、WAV 也以 RIFF 开头，只看前 4 字节会把它们误认成 webp。</p>
     */
    @Test
    public void shouldRejectRiffContainerThatIsNotWebp() {
        // RIFF 头 + 非 WEBP 标识。
        byte[] content = {
                (byte) 0x52, (byte) 0x49, (byte) 0x46, (byte) 0x46,
                (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x00,
                (byte) 0x41, (byte) 0x56, (byte) 0x49, (byte) 0x20
        };

        // 期望识别失败。
        assertNull(validator.detect(content));
    }

    /**
     * 验证 PDF 文件头能被识别为 pdf。
     */
    @Test
    public void shouldResolvePdfFormat() {
        // PDF 以 %PDF- 开头，后接版本号。
        byte[] content = {
                (byte) 0x25, (byte) 0x50, (byte) 0x44, (byte) 0x46,
                (byte) 0x2D, (byte) 0x31, (byte) 0x2E, (byte) 0x37
        };

        // 期望识别为 pdf，MIME 为 application/pdf。
        assertEquals("pdf", validator.detect(content).ext());
        assertEquals("application/pdf", validator.detect(content).contentType());
    }

    /**
     * 验证伪造扩展名（内容不属于已支持格式）会被拒绝。
     */
    @Test
    public void shouldRejectUnknownContent() {
        // 内容头部不属于任何已支持魔数，即使扩展名写成 png 也应拒绝。
        byte[] content = {(byte) 0x00, (byte) 0x01, (byte) 0x02, (byte) 0x03};

        // 期望返回 null，表示无法识别。
        assertNull(validator.detect(content));
    }

    /**
     * 验证空内容会被拒绝。
     */
    @Test
    public void shouldRejectEmptyContent() {
        // 空内容无法判定类型，期望返回 null。
        assertNull(validator.detect(new byte[0]));
        assertNull(validator.detect(null));
    }

    /**
     * 验证扩展名到 MIME 类型的映射。
     */
    @Test
    public void shouldResolveContentType() {
        // 逐项校验已支持格式对应的 MIME 类型。
        assertEquals("image/jpeg", validator.resolveContentType("jpg"));
        assertEquals("image/jpeg", validator.resolveContentType("jpeg"));
        assertEquals("image/png", validator.resolveContentType("png"));
        assertEquals("image/gif", validator.resolveContentType("gif"));
        assertEquals("image/webp", validator.resolveContentType("webp"));
        assertEquals("application/pdf", validator.resolveContentType("pdf"));

        // 未知扩展名与空值均返回 null。
        assertNull(validator.resolveContentType("bmp"));
        assertNull(validator.resolveContentType(null));
    }
}
