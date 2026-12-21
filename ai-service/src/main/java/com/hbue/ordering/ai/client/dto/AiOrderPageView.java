package com.hbue.ordering.ai.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * 订单服务「我的订单」列表响应的最小视图。
 *
 * <p>AI 工具只读取回答所需字段，未声明字段由 Jackson 忽略，避免因下游新增字段
 * 导致反序列化失败。保留字段与 order-service 的 {@code OrderPageVO} 对齐。</p>
 *
 * @param items      当前页订单摘要
 * @param nextCursor 下一页游标，工具不使用，仅保证结构完整
 * @param hasMore    是否还有更多
 * @author order-system
 * @date 2026-12-21
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AiOrderPageView(List<AiOrderSummaryView> items, String nextCursor, boolean hasMore) {
}
