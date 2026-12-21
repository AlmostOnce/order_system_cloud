package com.hbue.ordering.file.controller;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import com.hbue.ordering.file.config.FilePolicyProperties;
import com.hbue.ordering.file.model.FileContent;
import com.hbue.ordering.file.service.FileStorageService;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * 文件归属只供服务端验证，不向浏览器返回上传者内部主键。
 *
 * <p>除归属三元组外，这里还回传文件所属的类型组：调用方要判断「我这次接不接受这一类文件」，
 * 而类型组规则只在文件服务侧维护，调用方不应复制一份扩展名白名单。回传组名而不是扩展名，
 * 等于把授权判定的口径统一到一处。</p>
 *
 * @author order-system
 * @date 2026-10-16
 */
@RestController
@RequestMapping("/internal/files")
public class FileBindingInternalController {

    /**
     * 内部调用凭据校验器。
     */
    private final InternalScopeTokenVerifier verifier;

    /**
     * 文件存储服务。
     */
    private final FileStorageService files;

    /**
     * 文件类型策略，用于由业务类型反查类型组名。
     */
    private final FilePolicyProperties policies;

    /**
     * 创建内部文件元数据控制器。
     *
     * @param verifier 内部调用凭据校验器
     * @param files    文件存储服务
     * @param policies 文件类型策略
     */
    public FileBindingInternalController(InternalScopeTokenVerifier verifier, FileStorageService files,
                                         FilePolicyProperties policies) {
        this.verifier = verifier;
        this.files = files;
        this.policies = policies;
    }

    /**
     * 内部元数据视图。
     *
     * <p>除归属与类型组外，还回传文件名、扩展名、字节数与内容摘要：知识库登记需要把
     * 这些值写入台账，且摘要用于在拉取原件时核对内容未被替换。字段全部来自文件服务，
     * 调用方不接受客户端自行填写。</p>
     *
     * @param fileKey     文件键
     * @param bizType     业务类型
     * @param bizRef      关联业务主键，可为空
     * @param contentType MIME 类型
     * @param fileGroup   业务类型所属的类型组；未登记时为 null
     * @param uploaderId  上传者用户 ID
     * @param originalName 原始文件名
     * @param fileExt     扩展名
     * @param fileSize    字节数
     * @param sha256      内容摘要
     */
    public record BindingMeta(String fileKey, String bizType, Long bizRef, String contentType,
                              String fileGroup, Long uploaderId, String originalName, String fileExt,
                              Long fileSize, String sha256) {
    }

    /**
     * 按文件键读取归属与类型信息。
     *
     * @param token   内部调用凭据
     * @param fileKey 文件键
     * @return 元数据
     */
    @GetMapping("/{fileKey}")
    public ApiResponse<BindingMeta> metadata(@RequestHeader(value = "X-Internal-Token", required = false) String token,
                                             @PathVariable("fileKey") String fileKey) {
        verifier.verify(token);
        var file = files.getMeta(fileKey);
        return ApiResponse.success(new BindingMeta(
                file.getFileKey(),
                file.getBizType(),
                file.getBizRef(),
                file.getContentType(),
                policies.groupNameOf(file.getBizType()),
                file.getUploaderId(),
                file.getOriginalName(),
                file.getFileExt(),
                file.getFileSize(),
                file.getSha256()));
    }

    /**
     * 内部逻辑删除知识库原件。
     *
     * <p>与内容读取使用同一限制：只有 {@code KNOWLEDGE} 组允许内部删除，避免内部令牌
     * 变成可删除任意用户文件的通用通道。删除由平台服务代为执行，因此按系统管理员
     * 语义跳过「上传人本人」判定；调用方负责只对已确认下线的知识文档发起删除。</p>
     *
     * @param token   内部调用凭据
     * @param fileKey 文件键
     * @return 无数据的成功响应
     * @throws BusinessException 凭据错误、文件不存在或类型组不允许内部删除时抛出
     */
    @DeleteMapping("/{fileKey}")
    public ApiResponse<Void> delete(@RequestHeader(value = "X-Internal-Token", required = false) String token,
                                    @PathVariable("fileKey") String fileKey) {
        verifier.verify(token);

        // 先确认类型组再删除：内部入口只服务知识库原件，其它业务文件必须走各自的删除流程。
        String group = policies.groupNameOf(files.getMeta(fileKey).getBizType());
        if (!"KNOWLEDGE".equalsIgnoreCase(group)) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN, "该文件不允许内部删除");
        }

        // 操作者编号使用 0 表示平台内部操作；删除本身不按上传人校验。
        files.delete(fileKey, 0L, true);
        return ApiResponse.success(null);
    }

    /**
     * 内部读取知识库原件内容。
     *
     * <p>只放行 {@code KNOWLEDGE} 组：内部令牌能证明调用方是平台服务，但不能证明它有权读取
     * 任意用户的文件，因此按最小权限限定到知识库原件，避免内部接口变成绕过用户鉴权的通用
     * 下载通道。网关不路由 {@code /internal/**}，调用方只能来自内网服务。</p>
     *
     * <p>响应体以流写出，不把 20MB 文档读成字节数组；长度取元数据中的字节数，
     * 与内容一起构成可校验的传输契约。</p>
     *
     * @param token   内部调用凭据
     * @param fileKey 文件键
     * @return 文件内容流
     * @throws BusinessException 凭据错误、文件不存在或类型组不允许内部读取时抛出
     */
    @GetMapping("/{fileKey}/content")
    public ResponseEntity<Resource> content(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @PathVariable("fileKey") String fileKey) {
        verifier.verify(token);

        // 先校验类型组再打开内容流：拒绝时不创建流，也就不存在流泄漏。
        String group = policies.groupNameOf(files.getMeta(fileKey).getBizType());
        if (!"KNOWLEDGE".equalsIgnoreCase(group)) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN, "该文件不允许内部读取");
        }

        // 服务层会再次校验未删除与内容黑名单，内部接口不绕过任何读取约束。
        FileContent content = files.loadContent(fileKey);

        HttpHeaders headers = new HttpHeaders();
        if (content.getContentType() != null) {
            headers.setContentType(MediaType.parseMediaType(content.getContentType()));
        }
        // 内部调用不涉及浏览器展示，但仍禁止嗅探；内容属于私有数据，不允许中间层缓存。
        headers.set("X-Content-Type-Options", "nosniff");
        headers.setCacheControl("private, no-store");
        if (content.getContentLength() > 0) {
            headers.setContentLength(content.getContentLength());
        }
        return ResponseEntity.ok()
                .headers(headers)
                .body(new SizedInputStreamResource(content.getContentStream(), content.getContentLength()));
    }

    /**
     * 内部封禁请求体。
     *
     * @param reason     封禁原因，可为空（服务端用统一占位）
     * @param operatorId 执行处置的管理员用户 ID
     */
    public record BanRequest(String reason, Long operatorId) {
    }

    /**
     * 按内容封禁文件并删除当前文件键（违规头像处置等场景专用）。
     *
     * <p>只有内部凭据能调用：封禁是平台级内容处置，不属于任何管理端页面直接操作
     * 文件域的范畴，统一由持有处置语义的业务服务（当前是用户服务的头像重置）发起。
     * 幂等：重复封禁同一文件键时，第二次起黑名单查重跳过、文件已删除走 404，
     * 调用方无需为此做特殊处理。</p>
     *
     * @param token   内部调用凭据
     * @param fileKey 目标文件键
     * @param request 封禁原因与操作者
     * @return 无数据的成功响应
     */
    @PostMapping("/{fileKey}/ban")
    public ApiResponse<Void> ban(@RequestHeader(value = "X-Internal-Token", required = false) String token,
                                 @PathVariable("fileKey") String fileKey,
                                 @RequestBody(required = false) BanRequest request) {
        verifier.verify(token);
        String reason = request == null ? null : request.reason();
        Long operatorId = request == null ? null : request.operatorId();
        files.banContent(fileKey, reason, operatorId);
        return ApiResponse.success(null);
    }
}
