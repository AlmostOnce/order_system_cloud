package com.hbue.ordering.ai.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.List;

/**
 * 购物车摘要的 AI 工具视图。
 *
 * @param windows         按窗口分组的购物车内容
 * @param totalQuantity   购物车商品总件数
 * @param checkedQuantity 已勾选件数
 * @param checkedAmount   已勾选金额
 * @author order-system
 * @date 2026-12-21
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AiCartView(List<AiCartWindowView> windows, long totalQuantity,
                         long checkedQuantity, BigDecimal checkedAmount) {
}
