package com.hbue.ordering.ai.dto;

import java.math.BigDecimal;

/**
 * 单条菜单语义检索命中结果。
 *
 * <p>字段来自向量文档 metadata 的快照：同步时写入，因此可能比 product-service 当前
 * 数据滞后一个同步周期。调用方若需展示实时价格或判断能否下单，应再用 productId、
 * windowId 回查商品服务的权威接口，不能直接把这里的 price 当作下单价格依据。</p>
 *
 * @param docId               Milvus 文档主键，形如 {@code menu:123}
 * @param productId           菜品 ID
 * @param productName         菜品名称
 * @param description         菜品描述，可能为空
 * @param categoryId          分类 ID，可能为空（菜品未归类时）
 * @param categoryName        分类名称，可能为空
 * @param windowId            档口 ID
 * @param windowName          档口名称
 * @param restaurantId        餐厅 ID
 * @param restaurantName      餐厅名称
 * @param restaurantLocation  餐厅位置，可能为空
 * @param price               菜品价格快照，可能为空；以数据库十进制字符串保存后还原
 * @param imageUrl            菜品图片地址，可能为空
 * @param score               COSINE 相似度分数，越大越相似；由 Spring AI 注入
 * @author order-system
 * @date 2026-12-17
 */
public record AiVectorSearchHit(
        String docId,
        Long productId,
        String productName,
        String description,
        Long categoryId,
        String categoryName,
        Long windowId,
        String windowName,
        Long restaurantId,
        String restaurantName,
        String restaurantLocation,
        BigDecimal price,
        String imageUrl,
        Double score
) {
}
