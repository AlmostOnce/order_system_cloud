package com.hbue.ordering.ai.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * 工单向量索引请求（仅服务间内部接口使用）。
 *
 * <p>{@code text} 由 support-service 先脱敏并只拼接类型、分类标签与脱敏问题描述；
 * ai-service 入库前仍会用共享脱敏器二次清洗。不接收学生 user_id、订单号、内部备注或图片键。</p>
 *
 * @param ticketId     公开工单 UUID（36 字符，直接作为 Milvus 主键，满足 doc_id VARCHAR(36) 约束）
 * @param sourceId     support-service 工单内部数字主键，仅作台账关联编号
 * @param windowId     档口编号，可空（软件工单为空）
 * @param type         工单类型编码：DINING / SOFTWARE
 * @param restaurantId 所属餐厅编号，可空
 * @param text         待向量化的脱敏问题文本
 * @author order-system
 * @date 2026-12-24
 */
public record AiTicketIndexRequest(
        @NotBlank(message = "工单标识不能为空")
        @Size(max = 36, message = "工单标识最长 36 字符")
        String ticketId,
        @NotNull(message = "来源主键不能为空")
        @Positive(message = "来源主键必须为正数")
        Long sourceId,
        Long windowId,
        @NotBlank(message = "工单类型不能为空")
        @Size(max = 16, message = "工单类型最长 16 字符")
        String type,
        Long restaurantId,
        @NotBlank(message = "工单索引文本不能为空")
        @Size(max = 2000, message = "工单索引文本过长")
        String text) {
}
