package com.hbue.ordering.ai.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 管理端登记知识文档请求。
 *
 * <p>只提交文件键，不提交文件内容或文件名：原件已由管理端直传文件服务，AI 服务在
 * 登记时按业务类型 {@code AI_KNOWLEDGE_DOC} 与 {@code KNOWLEDGE} 类型组回查归属，
 * 文件名、摘要与大小全部取文件服务的返回值，避免客户端伪造台账信息。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@Data
public class AiKnowledgeDocumentCreateRequest {

    /**
     * 文档标题，检索结果与来源引用都会展示。
     */
    @NotBlank(message = "标题不能为空")
    @Size(max = 200, message = "标题最长 200 个字符")
    private String title;

    /**
     * 分类编码，例如 rule、faq、guide、notice、nutrition。
     */
    @NotBlank(message = "分类不能为空")
    @Size(max = 64, message = "分类最长 64 个字符")
    private String category;

    /**
     * 文件服务返回的原件键，必须为 32 位十六进制。
     */
    @NotBlank(message = "文件键不能为空")
    @Pattern(regexp = "[0-9a-fA-F]{32}", message = "文件键格式不正确")
    private String fileKey;
}
