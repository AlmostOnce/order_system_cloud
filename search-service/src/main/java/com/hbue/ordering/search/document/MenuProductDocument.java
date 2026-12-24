package com.hbue.ordering.search.document;

import org.springframework.data.annotation.Id;
import org.springframework.data.elasticsearch.annotations.Document;
import org.springframework.data.elasticsearch.annotations.Field;
import org.springframework.data.elasticsearch.annotations.FieldType;
import org.springframework.data.elasticsearch.annotations.Setting;

import java.math.BigDecimal;
import java.util.List;

/**
 * Elasticsearch 中的一份可售菜品快照；ID 由窗口和菜品 ID 组成。
 *
 * <p>{@code tasteTags} 保存由商品规格按共享口味词表归一化后的受控编码，使用 Keyword
 * 类型支持精确的包含与排除过滤；{@code mandatoryTasteTags} 保存无法通过换规格避开的
 * 固定口味编码，排除过滤只使用该字段，避免误杀可调口味的菜品。旧索引文档没有这些
 * 字段时按空数组处理，需要通过现有全量重建与别名切换流程补齐映射后再启用口味硬过滤。</p>
 */
@Document(indexName = "menu-products-current", createIndex = false)
@Setting(shards = 1, replicas = 0)
public class MenuProductDocument {
    @Id
    private String id;
    @Field(type = FieldType.Long)
    private Long productId;
    @Field(type = FieldType.Long)
    private Long categoryId;
    @Field(type = FieldType.Long)
    private Long windowId;
    @Field(type = FieldType.Long)
    private Long restaurantId;
    @Field(type = FieldType.Text, analyzer = "cjk")
    private String restaurantName;
    @Field(type = FieldType.Keyword)
    private String restaurantLocation;
    @Field(type = FieldType.Text, analyzer = "cjk")
    private String windowName;
    @Field(type = FieldType.Text, analyzer = "cjk")
    private String categoryName;
    @Field(type = FieldType.Search_As_You_Type, analyzer = "cjk")
    private String productName;
    @Field(type = FieldType.Text, analyzer = "cjk")
    private String description;
    @Field(type = FieldType.Keyword, index = false)
    private String imageUrl;
    @Field(type = FieldType.Double)
    private BigDecimal price;
    @Field(type = FieldType.Integer)
    private Integer sortOrder;
    /**
     * 受控口味编码列表，例如 {@code SPICE:NONE}、{@code FLAVOR:LIGHT}。
     *
     * <p>只存词表内编码，不做分词；空列表表示该菜品没有可识别的口味规格。</p>
     */
    @Field(type = FieldType.Keyword)
    private List<String> tasteTags;
    /**
     * 固定口味编码列表，始终是 {@link #tasteTags} 的子集。
     *
     * <p>只用于排除过滤：用户明确排斥某口味时，仅排除无法避开该口味的菜品。</p>
     */
    @Field(type = FieldType.Keyword)
    private List<String> mandatoryTasteTags;

    public MenuProductDocument() {
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public Long getProductId() {
        return productId;
    }

    public void setProductId(Long v) {
        productId = v;
    }

    public Long getCategoryId() {
        return categoryId;
    }

    public void setCategoryId(Long v) {
        categoryId = v;
    }

    public Long getWindowId() {
        return windowId;
    }

    public void setWindowId(Long v) {
        windowId = v;
    }

    public Long getRestaurantId() {
        return restaurantId;
    }

    public void setRestaurantId(Long v) {
        restaurantId = v;
    }

    public String getRestaurantName() {
        return restaurantName;
    }

    public void setRestaurantName(String v) {
        restaurantName = v;
    }

    public String getRestaurantLocation() {
        return restaurantLocation;
    }

    public void setRestaurantLocation(String v) {
        restaurantLocation = v;
    }

    public String getWindowName() {
        return windowName;
    }

    public void setWindowName(String v) {
        windowName = v;
    }

    public String getCategoryName() {
        return categoryName;
    }

    public void setCategoryName(String v) {
        categoryName = v;
    }

    public String getProductName() {
        return productName;
    }

    public void setProductName(String v) {
        productName = v;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String v) {
        description = v;
    }

    public String getImageUrl() {
        return imageUrl;
    }

    public void setImageUrl(String v) {
        imageUrl = v;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public void setPrice(BigDecimal v) {
        price = v;
    }

    public Integer getSortOrder() {
        return sortOrder;
    }

    public void setSortOrder(Integer v) {
        sortOrder = v;
    }

    public List<String> getTasteTags() {
        return tasteTags;
    }

    public void setTasteTags(List<String> v) {
        tasteTags = v;
    }

    public List<String> getMandatoryTasteTags() {
        return mandatoryTasteTags;
    }

    public void setMandatoryTasteTags(List<String> v) {
        mandatoryTasteTags = v;
    }
}
