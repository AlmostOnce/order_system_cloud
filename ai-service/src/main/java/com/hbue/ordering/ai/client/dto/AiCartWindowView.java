package com.hbue.ordering.ai.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.List;

/**
 * 购物车窗口分组的 AI 工具视图。
 *
 * @param windowId      窗口主键
 * @param windowActive  窗口是否仍在营业
 * @param items         该窗口下的购物车条目
 * @param checkedAmount 该窗口已勾选金额
 * @author order-system
 * @date 2026-12-21
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AiCartWindowView(Long windowId, boolean windowActive,
                               List<AiCartItemView> items, BigDecimal checkedAmount) {
}
