package com.hbue.ordering.ai.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;

/**
 * 订单商品摘要的 AI 工具与画像视图。
 *
 * <p>新增 {@code productId}、{@code specificationText}、{@code refundedQuantity} 三个可选字段
 * 供 P2-5 画像按实选规格归一化口味与扣除退款份数使用；字段均为下游 {@code OrderItemVO} 既有字段，
 * Jackson 自动填充，旧调用方未读取时无影响。保留原 3 参构造器兼容既有测试与调用代码。</p>
 *
 * @param productId          菜品内部编号（可空）
 * @param productName        商品名称
 * @param quantity           购买数量
 * @param unitPrice          单价
 * @param specificationText  下单时实选规格文字快照，格式为「组名：选项名」，多条以「；」分隔（可空）
 * @param refundedQuantity   已退款份数（可空，按 0 处理）
 * @author order-system
 * @date 2026-12-21
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AiOrderItemView(Long productId, String productName, Integer quantity, BigDecimal unitPrice,
                              String specificationText, Integer refundedQuantity) {

    /** 兼容仅提供名称、数量与单价的调用方。 */
    public AiOrderItemView(String productName, Integer quantity, BigDecimal unitPrice) {
        this(null, productName, quantity, unitPrice, null, null);
    }
}
