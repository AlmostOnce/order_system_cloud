package com.hbue.ordering.file.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import com.hbue.ordering.file.config.FilePolicyProperties;
import com.hbue.ordering.file.service.FileStorageService;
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
     * @param fileKey     文件键
     * @param bizType     业务类型
     * @param bizRef      关联业务主键，可为空
     * @param contentType MIME 类型
     * @param fileGroup   业务类型所属的类型组；未登记时为 null
     * @param uploaderId  上传者用户 ID
     */
    public record BindingMeta(String fileKey, String bizType, Long bizRef, String contentType,
                              String fileGroup, Long uploaderId) {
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
                file.getUploaderId()));
    }
}
