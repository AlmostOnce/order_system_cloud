package com.hbue.ordering.file.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.Audited;
import com.hbue.ordering.file.model.FileContent;
import com.hbue.ordering.file.service.FileBlacklistAdminService;
import com.hbue.ordering.file.vo.FileBlacklistItemVO;
import com.hbue.ordering.file.vo.FileBlacklistPageVO;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 系统管理员图片黑名单管理接口。
 *
 * <p>整个 Controller 限定 {@code SYSTEM_ADMIN}：图片黑名单是平台级内容治理，
 * 不属于餐厅或档口的经营范围。列表、拉黑、解封与预览共用同一前缀
 * {@code /files/admin/blacklist}，网关剥离 {@code /api} 后到达本服务。</p>
 *
 * <p>预览必须登录且由本接口读取文件流，不能返回公开的
 * {@code /files/{fileKey}/content} 地址：被封内容在内容接口上会统一 403，
 * 而 {@code <img>} 无法携带 Authorization 头。管理端用带令牌的二进制请求取流，
 * 在本地生成对象 URL，关闭对话框时释放。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@RestController
@Tag(name = "图片黑名单")
@RequestMapping("/files/admin/blacklist")
@PreAuthorize("hasRole('SYSTEM_ADMIN')")
public class FileBlacklistAdminController {

    /**
     * 图片黑名单管理服务。
     */
    private final FileBlacklistAdminService fileBlacklistAdminService;

    /**
     * 创建图片黑名单管理接口。
     *
     * @param fileBlacklistAdminService 图片黑名单管理服务
     */
    public FileBlacklistAdminController(FileBlacklistAdminService fileBlacklistAdminService) {
        this.fileBlacklistAdminService = fileBlacklistAdminService;
    }

    /**
     * 按条件检索黑名单记录。
     *
     * @param keyword 关键词，匹配对象键、来源文件键或原始文件名
     * @param bizType 业务类型筛选
     * @param status  状态筛选：1 生效、0 已解封
     * @param cursor  上一页返回的 nextCursor，首屏不传
     * @param size    每页条数
     * @return 游标分页的黑名单记录
     */
    @GetMapping
    public ApiResponse<FileBlacklistPageVO> list(
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "bizType", required = false) String bizType,
            @RequestParam(name = "status", required = false) Integer status,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "size", defaultValue = "20") int size
    ) {
        return ApiResponse.success(
                fileBlacklistAdminService.list(keyword, bizType, status, cursor, size)
        );
    }

    /**
     * 手动拉黑请求体。
     *
     * @param target 图片地址、32 位文件键或 64 位内容摘要
     * @param reason 拉黑原因，可为空
     */
    public record BanRequest(String target, String reason) {
    }

    /**
     * 按图片地址、文件键或内容摘要手动拉黑。
     *
     * <p>写操作留审计：拉黑会让所有引用该内容的图片同时失效，属于影响面较大的
     * 平台治理动作。快照记录请求体，便于事后核对管理员封的是哪张图。</p>
     *
     * @param jwt     当前登录操作者 JWT
     * @param request 目标与原因
     * @return 拉黑后的记录视图
     */
    @PostMapping("/ban")
    @Audited(action = "FILE_BLACKLIST_BAN", targetType = "FILE_BLACKLIST")
    public ApiResponse<FileBlacklistItemVO> ban(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody(required = false) BanRequest request
    ) {
        // 请求体缺省时按空目标处理，由服务层返回可读的参数错误，而不是空指针。
        String target = request == null ? null : request.target();
        String reason = request == null ? null : request.reason();
        return ApiResponse.success(
                fileBlacklistAdminService.ban(operatorId(jwt), target, reason)
        );
    }

    /**
     * 解封一条黑名单记录。
     *
     * @param jwt 当前登录操作者 JWT
     * @param id  黑名单记录主键
     * @return 空成功响应
     */
    @PostMapping("/{id}/revoke")
    @Audited(action = "FILE_BLACKLIST_REVOKE", targetType = "FILE_BLACKLIST", targetId = "#id")
    public ApiResponse<Void> revoke(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("id") Long id
    ) {
        fileBlacklistAdminService.revoke(operatorId(jwt), id);
        return ApiResponse.success(null);
    }

    /**
     * 读取被封图片的原始内容用于预览。
     *
     * <p>缓存策略固定为 {@code private, no-store}：证据图片只在当前管理员会话内可见，
     * 不允许中间层缓存；关闭预览后浏览器也不再持有副本。</p>
     *
     * @param id 黑名单记录主键
     * @return 图片内容流式响应
     */
    @GetMapping("/{id}/preview")
    public ResponseEntity<Resource> preview(@PathVariable("id") Long id) {
        FileContent content = fileBlacklistAdminService.preview(id);

        HttpHeaders headers = new HttpHeaders();
        if (content.getContentType() != null) {
            headers.setContentType(MediaType.parseMediaType(content.getContentType()));
        }
        headers.setContentDisposition(
                ContentDisposition.inline()
                        .filename(safeFileName(content.getOriginalName()), StandardCharsets.UTF_8)
                        .build()
        );
        headers.set("X-Content-Type-Options", "nosniff");
        headers.setCacheControl("private, no-store");

        // 流式响应无法由容器推断长度；长度为 0 视作未知，交给分块传输。
        if (content.getContentLength() > 0) {
            headers.setContentLength(content.getContentLength());
        }

        return ResponseEntity.ok()
                .headers(headers)
                .body(new SizedInputStreamResource(
                        content.getContentStream(), content.getContentLength()));
    }

    /**
     * 从已通过资源服务器校验的 JWT 中取出当前操作者 ID。
     *
     * @param jwt 当前登录操作者 JWT
     * @return 操作者用户 ID
     */
    private Long operatorId(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());
    }

    /**
     * 清洗响应头中的文件名，丢弃引号、换行与控制字符。
     *
     * @param originalName 原始文件名
     * @return 可安全写入响应头的文件名
     */
    private String safeFileName(String originalName) {
        if (originalName == null || originalName.isBlank()) {
            return "banned-image";
        }
        StringBuilder builder = new StringBuilder(originalName.length());
        for (int index = 0; index < originalName.length(); index++) {
            char current = originalName.charAt(index);
            if (current == '"' || current < 0x20 || current == 0x7F) {
                continue;
            }
            builder.append(current);
        }
        return builder.length() == 0 ? "banned-image" : builder.toString();
    }

    /**
     * 带显式长度的输入流资源，避免 {@link InputStreamResource} 用
     * {@code available()} 推断出错误长度。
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
            super(inputStream, "banned image");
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
