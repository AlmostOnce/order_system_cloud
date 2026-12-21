package com.hbue.ordering.ai.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;

/**
 * 购物车条目的 AI 工具视图。
 *
 * <p>只保留商品名、数量、勾选与可售状态、价格相关字段；规格、版本号与选择键
 * 不参与回答且会被忽略。</p>
 *
 * @param productName         商品名称
 * @param quantity            数量
 * @param checked             是否勾选
 * @param available           是否仍可售
 * @param unavailableReason   不可售原因
 * @param unitPrice           单价
 * @param lineAmount          行小计
 * @author order-system
 * @date 2026-12-21
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AiCartItemView(String productName, int quantity, boolean checked, boolean available,
                             String unavailableReason, BigDecimal unitPrice, BigDecimal lineAmount) {
}
