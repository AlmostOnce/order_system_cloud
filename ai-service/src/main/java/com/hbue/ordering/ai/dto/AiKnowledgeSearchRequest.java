package com.hbue.ordering.ai.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 知识库检索请求，供对话工具、帮助中心与管理端联调复用。
 *
 * <p>只读查询，不修改台账或向量。集合名、模型与过滤表达式结构由服务端决定，
 * 调用方只能提供查询词、条数、相似度阈值与分类编码，避免注入任意 Milvus 表达式。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@Data
public class AiKnowledgeSearchRequest {

    /**
     * 需要查询的规则或帮助问题。
     */
    @NotBlank(message = "查询内容不能为空")
    @Size(max = 500, message = "查询内容最长 500 个字符")
    private String query;

    /**
     * 期望返回条数；为空使用配置默认值，上限由服务端配置收敛。
     */
    @Min(value = 1, message = "topK 至少为 1")
    @Max(value = 100, message = "topK 过大")
    private Integer topK;

    /**
     * 最低相似度阈值（0~1）；为空使用配置默认值。
     */
    @DecimalMin(value = "0.0", message = "相似度阈值不能小于 0")
    @DecimalMax(value = "1.0", message = "相似度阈值不能大于 1")
    private Double minSimilarity;

    /**
     * 分类编码过滤，可为空表示全部分类。
     */
    @Size(max = 64, message = "分类最长 64 个字符")
    private String category;
}
