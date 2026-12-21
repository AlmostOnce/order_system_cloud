package com.hbue.ordering.file.storage;

import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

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
 * <p>可识别的二进制格式：{@code jpg/jpeg/png/gif/webp/pdf}；{@code md/txt/json} 没有魔数，
 * 由 {@link #detectText(byte[], String)} 单独做 UTF-8 文本校验。刻意不识别 docx/xlsx——它们本质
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
     * 需要文本校验的扩展名：只放行知识库使用的 Markdown、纯文本与 JSON。
     *
     * <p>JSON 同样是 UTF-8 文本，没有魔数，必须走严格文本校验；是否允许上传仍由
     * 业务类型所属的类型组决定，这里只负责识别。</p>
     */
    private static final Set<String> TEXT_EXTENSIONS = Set.of("md", "txt", "json");

    /**
     * 文本样本中允许出现的控制字符占比上限。
     *
     * <p>纯文本正常只包含换行、制表与可打印字符；二进制内容解码后通常会出现大量控制字符，
     * 比例超过该阈值即判定为「改名成 .txt 的二进制文件」。</p>
     */
    private static final double MAX_CONTROL_CHAR_RATIO = 0.01d;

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
     * 判断扩展名是否属于需要文本校验的格式。
     *
     * <p>只用于魔数无法识别的 {@code md} / {@code txt} / {@code json}。其它格式仍走
     * 二进制魔数校验，不要在调用方把该方法当成「允许上传」的判断。</p>
     *
     * @param ext 原始文件名中的小写扩展名
     * @return 需要文本校验返回 true
     */
    public boolean isTextExtension(String ext) {
        return ext != null && TEXT_EXTENSIONS.contains(ext.toLowerCase(Locale.ROOT));
    }

    /**
     * 校验纯文本样本并返回识别结果。
     *
     * <p>md/txt/json 没有魔数，无法像图片/PDF 那样只看文件头。这里做三层校验：
     * 严格 UTF-8 解码（非法字节直接拒绝）、拒绝 NUL 字节（二进制内容的典型特征）、
     * 控制字符占比不超过 1%。下载侧仍由类型组强制 {@code attachment} 并带
     * {@code X-Content-Type-Options: nosniff}，因此即使内容带有 HTML 片段也不会被浏览器执行。</p>
     *
     * @param sample 文件前部样本字节（建议 8KB）
     * @param ext    原始扩展名，必须是 md、txt 或 json
     * @return 识别结果；扩展名不支持、为空或校验失败时返回 null
     */
    public DetectedFormat detectText(byte[] sample, String ext) {
        // 只接受白名单内的文本扩展名，其它扩展名不能被文本分支兜底放行。
        if (sample == null || sample.length == 0 || !isTextExtension(ext)) {
            return null;
        }

        // NUL 字节不会出现在正常文本中，出现即视为二进制内容。
        for (byte value : sample) {
            if (value == 0) {
                return null;
            }
        }

        // 严格解码：非法 UTF-8 序列不能被替换字符掩盖后当作正常文本入库。
        String text = decodeUtf8(sample);
        if (text == null || text.isEmpty()) {
            return null;
        }

        // 统计控制字符；换行、回车与制表是正常排版字符，不计入异常。
        int controlChars = 0;
        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            if (current == '\t' || current == '\n' || current == '\r') {
                continue;
            }
            if (Character.isISOControl(current)) {
                controlChars++;
            }
        }
        // 至少允许 1 个控制字符，避免极短样本因四舍五入被误判。
        int allowed = Math.max(1, (int) (text.length() * MAX_CONTROL_CHAR_RATIO));
        if (controlChars > allowed) {
            return null;
        }

        String normalized = ext.toLowerCase(Locale.ROOT);
        return new DetectedFormat(normalized, resolveContentType(normalized));
    }

    /**
     * 严格按 UTF-8 解码样本。
     *
     * <p>样本按固定字节数截取时可能切断末尾的多字节字符，这种情况不是内容非法。
     * 因此从末尾回退最多 3 个字节重试，仍失败才判定为非 UTF-8 文本。</p>
     *
     * @param sample 样本字节
     * @return 解码后的文本；非法 UTF-8 返回 null
     */
    private String decodeUtf8(byte[] sample) {
        for (int trim = 0; trim <= 3 && trim < sample.length; trim++) {
            try {
                CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT);
                return decoder.decode(ByteBuffer.wrap(sample, 0, sample.length - trim)).toString();
            } catch (CharacterCodingException exception) {
                // 末尾被样本长度截断时继续回退；其它位置非法会在下一轮继续失败并最终返回 null。
            }
        }
        return null;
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
        if ("md".equals(ext)) {
            return "text/markdown; charset=utf-8";
        }
        if ("txt".equals(ext)) {
            return "text/plain; charset=utf-8";
        }
        if ("json".equals(ext)) {
            return "application/json; charset=utf-8";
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
