package com.hbue.ordering.file.controller;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.Audited;
import com.hbue.ordering.file.model.FileContent;
import com.hbue.ordering.file.service.FileStorageService;
import com.hbue.ordering.file.vo.FileMetaVO;
import com.hbue.ordering.file.vo.FileUploadVO;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 文件上传、元数据与内容读取接口。
 *
 * <p>上传、元数据查询与删除需要登录；内容读取接口在安全过滤链上匿名放行，便于前端
 * 直接用返回地址引用图片。但放行不等于公开：是否允许匿名取内容按类型组判定，
 * 禁止内联的组（文档）在读取时要求已认证，因此工单附件这类私有凭证不会因为
 * 文件键外流而被匿名下载。</p>
 *
 * <p>缓存策略同样按组分流——图片可被公共缓存加速，文档一律 {@code private, no-store}，
 * 避免代理缓存把已删除的凭证继续供出去。删除的归属与角色判定在 Service 层完成，
 * Controller 只负责取出 JWT 声明并转交业务调用。</p>
 *
 * @author order-system
 * @date 2026-10-16
 */
@RestController
@Tag(name = "文件接口")
@RequestMapping("/files")
public class FileController {

    /**
     * 系统管理员角色编码。
     */
    private static final String ROLE_SYSTEM_ADMIN = "SYSTEM_ADMIN";

    /**
     * 内联内容（图片）的缓存时长（秒）。
     */
    private static final long CONTENT_CACHE_SECONDS = 3600L;

    /**
     * 文件存储服务。
     */
    private final FileStorageService fileStorageService;

    /**
     * 创建文件接口 Controller。
     *
     * @param fileStorageService 文件存储服务
     */
    public FileController(FileStorageService fileStorageService) {
        this.fileStorageService = fileStorageService;
    }

    /**
     * 上传文件并登记元数据。
     *
     * @param jwt     当前登录用户 JWT
     * @param file    上传的文件
     * @param bizType 业务类型，可选；未登记的类型会被拒绝
     * @param bizRef  关联业务主键，可选
     * @return 上传结果
     */
    @PostMapping("/upload")
    public ApiResponse<FileUploadVO> upload(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "bizType", required = false) String bizType,
            @RequestParam(value = "bizRef", required = false) Long bizRef
    ) {
        // 上传者取自 JWT 的 sub 声明。
        Long uploaderId = Long.valueOf(jwt.getSubject());

        // 角色用于类型组的上传角色限制（如文档类型仅开放给报障双方）。
        List<String> roles = jwt.getClaimAsStringList("roles");

        // 转交服务层完成校验、落盘与元数据登记。
        return ApiResponse.success(
                fileStorageService.upload(file, bizType, bizRef, uploaderId, roles)
        );
    }

    /**
     * 按文件键查询文件元数据。
     *
     * @param fileKey 对外文件键
     * @return 文件元数据
     */
    @GetMapping("/{fileKey}")
    public ApiResponse<FileMetaVO> getMeta(
            @PathVariable("fileKey") String fileKey
    ) {
        return ApiResponse.success(fileStorageService.getMeta(fileKey));
    }

    /**
     * 按文件键读取文件内容，供图片直接引用或文档下载。
     *
     * <p>访问策略由类型组决定：内联组（图片）匿名可取，可被 {@code <img>} 直接引用；
     * 禁止内联的组（文档）要求请求已认证，未登录返回 401。下载方式同样按组分流——
     * 图片 {@code inline}，文档 {@code attachment}，因为 PDF 可以内嵌脚本与外部链接，
     * 内联等于把执行环境交给上传者。</p>
     *
     * <p>响应体以流写出：文档最大 20MB，若先读成字节数组，几个并发下载就会把堆占满。
     * 长度显式写进 Content-Length，容器无需自行推断，客户端也能显示下载进度。</p>
     *
     * @param jwt     当前登录用户 JWT，匿名请求时为 null
     * @param fileKey 对外文件键
     * @return 文件内容流式响应
     */
    @GetMapping("/{fileKey}/content")
    public ResponseEntity<Resource> loadContent(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("fileKey") String fileKey
    ) {
        // 从服务层取出内容流、类型、原始文件名、长度与下载方式。
        FileContent fileContent = fileStorageService.loadContent(fileKey);

        // 禁止内联的组按私有文件处理：内联意味着会被页面直接引用，必然匿名；
        // 反过来，不内联的组没有匿名的理由。
        if (!fileContent.isInline() && jwt == null) {
            throw new BusinessException(
                    CommonErrorCode.UNAUTHORIZED,
                    "该文件需要登录后下载"
            );
        }

        // 设置内容类型，禁止浏览器嗅探类型。
        HttpHeaders headers = new HttpHeaders();
        if (fileContent.getContentType() != null) {
            headers.setContentType(
                    MediaType.parseMediaType(fileContent.getContentType())
            );
        }

        // 内联或下载由类型组决定；文件名按 RFC 5987 编码，中文名才不会在部分客户端乱码。
        String fileName = safeFileName(fileContent.getOriginalName());
        ContentDisposition disposition = fileContent.isInline()
                ? ContentDisposition.inline()
                        .filename(fileName, StandardCharsets.UTF_8).build()
                : ContentDisposition.attachment()
                        .filename(fileName, StandardCharsets.UTF_8).build();
        headers.setContentDisposition(disposition);
        headers.set("X-Content-Type-Options", "nosniff");

        // 缓存按组分流：图片可被公共缓存；文档是私有凭证，不允许任何中间层留存副本，
        // 否则逻辑删除之后仍能通过缓存下载到。
        headers.setCacheControl(fileContent.isInline()
                ? "public, max-age=" + CONTENT_CACHE_SECONDS
                : "private, no-store");

        // 流式响应无法由容器推断长度，必须显式给出；长度为 0 视作未知，
        // 此时不写该头，交给容器用分块传输，避免误写成 Content-Length: 0 把内容截断。
        if (fileContent.getContentLength() > 0) {
            headers.setContentLength(fileContent.getContentLength());
        }

        // 以流返回文件内容，由消息转换器写出并关闭。
        return ResponseEntity.ok()
                .headers(headers)
                .body(new SizedInputStreamResource(
                        fileContent.getContentStream(), fileContent.getContentLength()));
    }

    /**
     * 逻辑删除文件记录。
     *
     * @param jwt     当前登录用户 JWT
     * @param fileKey 对外文件键
     * @return 空成功响应
     */
    @DeleteMapping("/{fileKey}")
    // 系统管理员删除任意文件属于运维兜底能力，必须留痕；学生删除自己上传的文件是常规操作，
    // 用 roles 过滤掉，避免审计表被日常删除刷满、真正需要追责的操作被淹没。
    @Audited(action = "FILE_DELETE", targetType = "FILE", targetId = "#fileKey", roles = {"SYSTEM_ADMIN"})
    public ApiResponse<Void> delete(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("fileKey") String fileKey
    ) {
        // 操作者取自 JWT 的 sub 声明。
        Long operatorId = Long.valueOf(jwt.getSubject());

        // 是否系统管理员由 JWT 的 roles 声明判定。
        fileStorageService.delete(fileKey, operatorId, isSystemAdmin(jwt));

        return ApiResponse.success(null);
    }

    /**
     * 判断当前 JWT 是否持有系统管理员角色。
     *
     * @param jwt 当前登录用户 JWT
     * @return 持有 SYSTEM_ADMIN 角色返回 true
     */
    private boolean isSystemAdmin(Jwt jwt) {
        // 取 roles 声明，缺失时视为无角色。
        List<String> roles = jwt.getClaimAsStringList("roles");
        if (roles == null) {
            return false;
        }

        // 使用普通循环判断是否包含系统管理员角色。
        for (String role : roles) {
            if (ROLE_SYSTEM_ADMIN.equals(role)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 清洗响应头中的文件名。
     *
     * <p>虽然 {@code ContentDisposition} 会给文件名加引号，引号与换行仍可能破坏响应头结构，
     * 控制字符也会让客户端解析异常，因此统一丢弃。长度已由服务层按列宽截断。</p>
     *
     * @param originalName 原始文件名
     * @return 可安全写入响应头的文件名
     */
    private String safeFileName(String originalName) {
        // 文件名缺失时使用占位名。
        if (originalName == null || originalName.isBlank()) {
            return "file";
        }

        // 逐字符过滤引号、换行与其它控制字符。
        StringBuilder builder = new StringBuilder(originalName.length());
        for (int index = 0; index < originalName.length(); index++) {
            char current = originalName.charAt(index);
            if (current == '"' || current < 0x20 || current == 0x7F) {
                continue;
            }
            builder.append(current);
        }

        // 全部字符都被过滤时退回占位名，避免空文件名。
        return builder.length() == 0 ? "file" : builder.toString();
    }

    /**
     * 带显式长度的输入流资源。
     *
     * <p>{@link InputStreamResource} 的 {@code contentLength()} 依赖流自身的
     * {@code available()}，对文件流并不准确；这里用元数据里的字节数覆盖，
     * 保证 Content-Length 与实体长度一致。流只被读取一次。</p>
     */
    private static final class SizedInputStreamResource extends InputStreamResource {

        /**
         * 内容字节数。
         */
        private final long contentLength;

        /**
         * 创建带长度的流资源。
         *
         * @param inputStream   内容输入流
         * @param contentLength 内容字节数
         */
        private SizedInputStreamResource(InputStream inputStream, long contentLength) {
            super(inputStream, "file content");
            this.contentLength = contentLength;
        }

        /**
         * {@inheritDoc}
         *
         * <p>返回 -1 表示长度未知，让消息转换器不要写入 Content-Length，
         * 而不是写一个 0 把实体截断。</p>
         */
        @Override
        public long contentLength() {
            return contentLength > 0 ? contentLength : -1;
        }
    }
}
