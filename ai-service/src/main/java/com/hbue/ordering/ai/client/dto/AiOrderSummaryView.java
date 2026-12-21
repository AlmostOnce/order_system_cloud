package com.hbue.ordering.ai.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.List;

/**
 * 订单摘要的 AI 工具视图。
 *
 * <p>只保留回答用户问题必要的字段：订单号、窗口、金额、状态、时间与商品明细；
 * 不接收用户编号、取餐码等与回答无关的敏感字段，这些字段即使下游返回也会被忽略。</p>
 *
 * @param orderId       订单主键
 * @param orderNo       订单号
 * @param windowId      窗口主键
 * @param windowName    窗口名称
 * @param totalAmount   订单原价
 * @param payableAmount 应付金额
 * @param status        订单状态
 * @param createdAt     下单时间（字符串形式，仅用于展示）
 * @param items         订单商品摘要
 * @author order-system
 * @date 2026-12-21
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AiOrderSummaryView(Long orderId, String orderNo, Long windowId, String windowName,
                                 BigDecimal totalAmount, BigDecimal payableAmount, String status,
                                 String createdAt, List<AiOrderItemView> items) {
}
