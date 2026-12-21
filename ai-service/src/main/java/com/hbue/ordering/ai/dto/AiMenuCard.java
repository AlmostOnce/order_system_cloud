package com.hbue.ordering.ai.dto;

import java.math.BigDecimal;

/**
 * 对话回答下方的菜品导航卡片。展示字段经商品服务回查，价格仅供展示，
 * 下单仍由商品和购物车服务校验。
 *
 * @param productId 菜品编号
 * @param windowId 档口编号，与菜品编号共同定位菜单
 * @param restaurantId 餐厅编号，可能为空
 * @param productName 菜品名称
 * @param windowName 档口名称
 * @param restaurantName 餐厅名称
 * @param price 当前展示价格
 * @param imageUrl 图片地址，可能为空
 * @param description 截断后的菜品简介
 */
public record AiMenuCard(Long productId, Long windowId, Long restaurantId,
                         String productName, String windowName, String restaurantName,
                         BigDecimal price, String imageUrl, String description) {
}
