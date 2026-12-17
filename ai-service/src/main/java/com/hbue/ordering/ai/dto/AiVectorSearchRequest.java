package com.hbue.ordering.ai.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 菜单语义检索请求。
 *
 * <p>检索只读，不修改任何业务或向量数据。查询词与过滤条件都由当前已认证用户传入，
 * 不能指定集合名、模型或原始 Milvus 表达式：集合由服务端配置决定，过滤条件经
 * {@code FilterExpressionBuilder} 参数化生成，避免注入任意表达式。</p>
 *
 * <p>返回结果是语义候选而非业务事实：菜品是否仍上架、价格与规格最终以 product-service
 * 的实时接口为准。过滤条件（窗口/餐厅/分类）基于上次同步写入 metadata 的快照值，
 * 存在同步周期内的短暂滞后。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Data
public class AiVectorSearchRequest {

    /**
     * 用户查询词（自然语言或菜品关键词）。必填；实际长度上限还受
     * {@code ai.vector.search.max-query-chars} 约束（默认 200 字符）。
     */
    @NotBlank(message = "搜索词不能为空")
    @Size(max = 2000, message = "搜索词过长")
    private String query;

    /**
     * 期望返回条数；为空时使用配置默认值（默认 8），上限由
     * {@code ai.vector.search.max-top-k}（默认 20）决定。
     */
    @Min(value = 1, message = "topK 至少为 1")
    @Max(value = 100, message = "topK 过大")
    private Integer topK;

    /**
     * 最低相似度阈值（COSINE 相似度，0~1）；为空时使用配置默认值（默认 0.25）。
     * 传 0 表示不按相似度过滤，只用 topK 截断。
     */
    @DecimalMin(value = "0.0", message = "相似度阈值不能小于 0")
    @DecimalMax(value = "1.0", message = "相似度阈值不能大于 1")
    private Double minSimilarity;

    /**
     * 档口 ID 过滤条件，可空；非空时只返回该档口的菜品向量。
     */
    @Positive(message = "档口 ID 必须为正数")
    private Long windowId;

    /**
     * 餐厅 ID 过滤条件，可空；非空时只返回该餐厅的菜品向量。
     */
    @Positive(message = "餐厅 ID 必须为正数")
    private Long restaurantId;

    /**
     * 菜品分类 ID 过滤条件，可空；非空时只返回该分类的菜品向量。
     */
    @Positive(message = "分类 ID 必须为正数")
    private Long categoryId;
}
