package com.hbue.ordering.ai.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 窗口摘要的 AI 工具视图。
 *
 * @param windowId    窗口主键
 * @param restaurantId 所属餐厅主键
 * @param windowName  窗口名称
 * @param description 窗口简介
 * @param location    位置描述
 * @param isOpen      是否营业（1 营业，0 停业）
 * @author order-system
 * @date 2026-12-21
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AiWindowView(Long windowId, Long restaurantId, String windowName,
                           String description, String location, Integer isOpen) {
}
