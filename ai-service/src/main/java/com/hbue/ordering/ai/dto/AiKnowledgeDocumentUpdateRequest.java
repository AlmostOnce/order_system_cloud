package com.hbue.ordering.ai.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 管理端修改知识文档请求。
 *
 * <p>{@code version} 是调用方读取详情时拿到的版本号，服务端据此做乐观锁校验：
 * 两位管理员同时修改同一篇文档时，后提交者收到 409 并刷新，而不是静默覆盖前者。
 * 只有标题、分类或原件发生变化才递增版本并触发重建。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@Data
public class AiKnowledgeDocumentUpdateRequest {

    /**
     * 调用方读取的文档版本，用于检测并发修改。
     */
    @NotNull(message = "文档版本不能为空")
    @Min(value = 1, message = "文档版本必须为正数")
    private Integer version;

    /**
     * 文档标题。
     */
    @NotBlank(message = "标题不能为空")
    @Size(max = 200, message = "标题最长 200 个字符")
    private String title;

    /**
     * 分类编码。
     */
    @NotBlank(message = "分类不能为空")
    @Size(max = 64, message = "分类最长 64 个字符")
    private String category;

    /**
     * 当前原件键；替换文件时提交新上传得到的键。
     */
    @NotBlank(message = "文件键不能为空")
    @Pattern(regexp = "[0-9a-fA-F]{32}", message = "文件键格式不正确")
    private String fileKey;
}
