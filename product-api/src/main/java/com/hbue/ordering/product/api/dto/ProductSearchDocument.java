package com.hbue.ordering.product.api.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 商品服务提供给搜索服务的当前可检索菜品快照。
 *
 * <p>{@code tasteTags} 是由启用规格按共享受控词表归一化出的口味编码列表；
 * 未知自由文本不进入该字段，避免搜索按口味硬过滤时误杀或误召回。旧版本调用方
 * 或上游未提供该字段时按空列表处理，保持反序列化兼容。</p>
 */
public record ProductSearchDocument(
        Long productId,
        Long categoryId,
        Long windowId,
        Long restaurantId,
        String restaurantName,
        String restaurantLocation,
        String windowName,
        String categoryName,
        String productName,
        String description,
        String imageUrl,
        BigDecimal price,
        Integer sortOrder,
        List<String> tasteTags
) {

    /**
     * 规范化可选口味标签，保证对外始终返回不可变列表而不是 null。
     */
    public ProductSearchDocument {
        tasteTags = tasteTags == null ? List.of() : List.copyOf(tasteTags);
    }

    /**
     * 兼容尚未提供口味标签的旧调用方。
     *
     * <p>{@code tasteTags} 加入记录后，旧代码里按 13 个参数构造快照的地方会直接编译失败。
     * 这里保留一个重载：没有口味标签时按空列表处理，语义与「该菜品没有可识别口味规格」
     * 一致，让未同步改造的模块不必在同一批次里一起改。</p>
     *
     * @param productId          菜品编号
     * @param categoryId         分类编号
     * @param windowId           窗口编号
     * @param restaurantId       餐厅编号
     * @param restaurantName     餐厅名称
     * @param restaurantLocation 餐厅位置
     * @param windowName         窗口名称
     * @param categoryName       分类名称
     * @param productName        菜品名称
     * @param description        菜品描述
     * @param imageUrl           图片地址
     * @param price              售价
     * @param sortOrder          排序值
     */
    public ProductSearchDocument(Long productId, Long categoryId, Long windowId, Long restaurantId,
                                  String restaurantName, String restaurantLocation, String windowName,
                                  String categoryName, String productName, String description, String imageUrl,
                                  BigDecimal price, Integer sortOrder) {
        this(productId, categoryId, windowId, restaurantId, restaurantName, restaurantLocation, windowName,
                categoryName, productName, description, imageUrl, price, sortOrder, List.of());
    }
}
