package com.hbue.ordering.ai.dto;

import java.math.BigDecimal;

/**
 * 单条菜单语义检索命中结果。
 *
 * <p>本 DTO 是「候选召回契约」而不是商品事实：字段来自向量文档 metadata 的快照，
 * 在向量同步时写入，因此可能比 product-service 当前数据滞后一个同步周期。为让调用方
 * 能判断新鲜度，响应中显式返回 {@code sourceType}（来源域）与 {@code snapshotAt}
 * （快照生成时间）；判断是否可售、价格与规格时，必须再用 productId、windowId 回查
 * 商品服务的权威接口，不能把这里的 price 或名称当作下单依据。</p>
 *
 * @param docId              Milvus 文档主键，形如 {@code menu:123}
 * @param sourceType         向量来源类型，菜单检索固定为 {@code menu_product}；用于让
 *                           调用方确认命中来自哪个数据域，后续同集合扩展其它来源时不会误用
 * @param snapshotAt         快照生成时间（ISO-8601 UTC，形如 {@code 2026-12-18T02:10:00Z}），
 *                           即本次同步从商品服务读取该菜品数据的时间；为空说明该文档由旧版本
 *                           同步写入、尚未重建，调用方应按「新鲜度未知」处理
 * @param productId          菜品 ID
 * @param productName        菜品名称
 * @param description        菜品描述，可能为空
 * @param categoryId         分类 ID，可能为空（菜品未归类时）
 * @param categoryName       分类名称，可能为空
 * @param windowId           档口 ID
 * @param windowName         档口名称
 * @param restaurantId       餐厅 ID
 * @param restaurantName     餐厅名称
 * @param restaurantLocation 餐厅位置，可能为空
 * @param price              菜品价格快照，可能为空；以数据库十进制字符串保存后还原
 * @param imageUrl           菜品图片地址，可能为空
 * @param score              COSINE 相似度分数，越大越相似；由 Spring AI 注入
 * @author order-system
 * @date 2026-12-17
 */
public record AiVectorSearchHit(
        String docId,
        String sourceType,
        String snapshotAt,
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
