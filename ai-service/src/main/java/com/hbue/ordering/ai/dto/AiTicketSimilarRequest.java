package com.hbue.ordering.ai.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 相似工单候选召回请求（内部接口）。
 *
 * <p>本请求只负责从工单独立集合按「来源类型 + 工单类型」召回候选，不做餐厅权限过滤。
 * 餐厅与角色可见性必须由 support-service 回查工单表后按操作者数据范围逐条复核。</p>
 *
 * @param text           当前工单脱敏问题文本，用于向量检索
 * @param type           工单类型编码，限定在同类型候选中召回
 * @param excludeTicketId 需要排除的当前工单 UUID，可空
 * @param topK           期望返回条数；为空时取服务端默认值，超上限按服务端上限截断
 * @param minSimilarity  最低 COSINE 相似度；为空取服务端默认值
 * @author order-system
 * @date 2026-12-24
 */
public record AiTicketSimilarRequest(
        @NotBlank(message = "查询文本不能为空")
        @Size(max = 2000, message = "查询文本过长")
        String text,
        @NotBlank(message = "工单类型不能为空")
        @Size(max = 16, message = "工单类型最长 16 字符")
        String type,
        @Size(max = 36, message = "排除工单标识最长 36 字符")
        String excludeTicketId,
        @Min(value = 1, message = "topK 至少为 1")
        @Max(value = 50, message = "topK 过大")
        Integer topK,
        @DecimalMin(value = "0.0", message = "相似度阈值不能小于 0")
        @DecimalMax(value = "1.0", message = "相似度阈值不能大于 1")
        Double minSimilarity) {
}
