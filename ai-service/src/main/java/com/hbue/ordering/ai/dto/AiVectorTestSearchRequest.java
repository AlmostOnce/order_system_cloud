package com.hbue.ordering.ai.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 测试向量检索请求。
 *
 * <p>仅检索来源类型为 {@code test_ingest} 的测试文档，不访问菜单菜品向量；用于和
 * {@code /ai/vectors/test/ingest} 配套验证“写入后能被语义检索命中”的完整链路。</p>
 *
 * <p>查询词长度上限沿用 {@code ai.vector.search.max-query-chars} 配置，topK 默认值与
 * 上限沿用 {@code ai.vector.search.default-top-k / max-top-k}，避免测试接口形成独立
 * 的未受控资源入口。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Data
public class AiVectorTestSearchRequest {

    /**
     * 查询词，必填；服务端先 trim，再按 Unicode 码点校验不超过配置上限。
     */
    @NotBlank(message = "搜索词不能为空")
    @Size(max = 2000, message = "搜索词过长")
    private String query;

    /**
     * 期望返回条数；为空时使用配置默认值，服务端校验范围为 1 到配置的最大 topK。
     */
    @Min(value = 1, message = "topK 至少为 1")
    @Max(value = 100, message = "topK 过大")
    private Integer topK;

    /**
     * 最低 COSINE 相似度阈值（0~1）；为空时使用配置默认值，传 0 表示不按阈值过滤。
     */
    @DecimalMin(value = "0.0", message = "相似度阈值不能小于 0")
    @DecimalMax(value = "1.0", message = "相似度阈值不能大于 1")
    private Double minSimilarity;
}
