package com.hbue.ordering.ai.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;

/**
 * 订单商品摘要的 AI 工具视图。
 *
 * @param productName 商品名称
 * @param quantity    数量
 * @param unitPrice   单价
 * @author order-system
 * @date 2026-12-21
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AiOrderItemView(String productName, Integer quantity, BigDecimal unitPrice) {
}
