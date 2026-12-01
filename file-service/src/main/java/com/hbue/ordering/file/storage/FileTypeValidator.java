package com.hbue.ordering.file.storage;

import org.springframework.stereotype.Component;

/**
 * 文件类型识别器。
 *
 * <p>先读取文件头的魔数（magic number）判定真实类型，再映射扩展名与 MIME，
 * 不信任客户端提交的扩展名或 Content-Type，避免把可执行内容伪装成图片。</p>
 *
 * <p>本类只做「识别」，不做「授权」：能识别出 pdf 不代表允许上传 pdf，
 * 是否放行由 {@code FileGroupPolicy} 按业务类型所属的类型组决定。这样放开某类格式
 * 只需调整配置，且不会顺带对所有业务类型生效。</p>
 *
 * <p>可识别的格式：{@code jpg/jpeg/png/gif/webp/pdf}。刻意不识别 docx/xlsx——它们本质
 * 是 zip，魔数与普通压缩包相同，要区分必须解压解析 OOXML，成本与攻击面都更高。</p>
 *
 * @author order-system
 * @date 2026-10-16
 */
@Component
public class FileTypeValidator {

    /**
     * JPEG 文件头魔数。
     */
    private static final byte[] MAGIC_JPEG = {
            (byte) 0xFF, (byte) 0xD8, (byte) 0xFF
    };

    /**
     * PNG 文件头魔数。
     */
    private static final byte[] MAGIC_PNG = {
            (byte) 0x89, (byte) 0x50, (byte) 0x4E, (byte) 0x47,
            (byte) 0x0D, (byte) 0x0A, (byte) 0x1A, (byte) 0x0A
    };

    /**
     * GIF 文件头魔数（GIF8）。
     */
    private static final byte[] MAGIC_GIF = {
            (byte) 0x47, (byte) 0x49, (byte) 0x46, (byte) 0x38
    };

    /**
     * WEBP 容器 RIFF 头魔数。
     */
    private static final byte[] MAGIC_RIFF = {
            (byte) 0x52, (byte) 0x49, (byte) 0x46, (byte) 0x46
    };

    /**
     * WEBP 格式标识。
     */
    private static final byte[] MAGIC_WEBP = {
            (byte) 0x57, (byte) 0x45, (byte) 0x42, (byte) 0x50
    };

    /**
     * PDF 文件头魔数（{@code %PDF-}）。
     *
     * <p>只比对前 5 字节：PDF 规范要求文件以 {@code %PDF-} 开头，版本号随后，
     * 与 JPEG 之类需要更长特征头的格式不同。</p>
     */
    private static final byte[] MAGIC_PDF = {
            (byte) 0x25, (byte) 0x50, (byte) 0x44, (byte) 0x46, (byte) 0x2D
    };

    /**
     * 根据文件头魔数识别真实格式。
     *
     * @param content 文件字节内容
     * @return 识别结果（扩展名 + MIME）；内容为空或无法识别时返回 null
     */
    public DetectedFormat detect(byte[] content) {
        // 内容为空时无法判定类型。
        if (content == null || content.length == 0) {
            return null;
        }

        // 依次匹配各类文件头的魔数，命中即返回识别结果。
        if (startsWith(content, MAGIC_JPEG, 0)) {
            return format("jpg");
        }
        if (startsWith(content, MAGIC_PNG, 0)) {
            return format("png");
        }
        if (startsWith(content, MAGIC_GIF, 0)) {
            return format("gif");
        }
        // WEBP 需同时满足前 4 字节为 RIFF、第 8-11 字节为 WEBP；
        // 只看 RIFF 会把 AVI、WAV 也认成图片。
        if (content.length >= 12
                && startsWith(content, MAGIC_RIFF, 0)
                && startsWith(content, MAGIC_WEBP, 8)) {
            return format("webp");
        }
        if (startsWith(content, MAGIC_PDF, 0)) {
            return format("pdf");
        }

        // 无法识别的内容一律返回 null，由调用方拒绝。
        return null;
    }

    /**
     * 组装识别结果，MIME 与扩展名共用一张映射表。
     *
     * @param ext 小写扩展名
     * @return 识别结果
     */
    private DetectedFormat format(String ext) {
        return new DetectedFormat(ext, resolveContentType(ext));
    }

    /**
     * 根据扩展名解析 MIME 类型。
     *
     * @param ext 小写扩展名
     * @return 对应的 MIME 类型；未知扩展名返回 null
     */
    public String resolveContentType(String ext) {
        // 扩展名为空时无法映射。
        if (ext == null || ext.isBlank()) {
            return null;
        }

        // 按扩展名映射已识别格式的 MIME 类型。
        if ("jpg".equals(ext) || "jpeg".equals(ext)) {
            return "image/jpeg";
        }
        if ("png".equals(ext)) {
            return "image/png";
        }
        if ("gif".equals(ext)) {
            return "image/gif";
        }
        if ("webp".equals(ext)) {
            return "image/webp";
        }
        if ("pdf".equals(ext)) {
            return "application/pdf";
        }

        // 未知扩展名返回 null。
        return null;
    }

    /**
     * 在指定偏移处比较字节前缀是否与魔数一致。
     *
     * @param content 待比较内容
     * @param magic   目标魔数
     * @param offset  比较起始偏移
     * @return 完全一致返回 true，否则返回 false
     */
    private boolean startsWith(byte[] content, byte[] magic, int offset) {
        // 剩余长度不足时直接判定不匹配。
        if (content.length < offset + magic.length) {
            return false;
        }

        // 逐字节比较前缀。
        for (int index = 0; index < magic.length; index++) {
            if (content[offset + index] != magic[index]) {
                return false;
            }
        }
        return true;
    }
}
