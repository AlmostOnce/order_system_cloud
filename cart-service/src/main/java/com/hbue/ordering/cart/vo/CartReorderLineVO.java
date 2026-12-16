package com.hbue.ordering.cart.vo;

import java.math.BigDecimal;

/**
 * 再来一单中成功写入购物车的一行。
 *
 * <p>同时带两个单价，是为了让前端能直接提示"价格有变动"，不必再查一次订单：</p>
 * <ul>
 *   <li>{@code orderedUnitPrice}：订单里的历史成交价；</li>
 *   <li>{@code unitPrice}：商品服务刚刚核定的当前价，购物车与结算页都按它计算。</li>
 * </ul>
 *
 * @param productId         菜品 ID
 * @param productName       商品服务核定的当前名称
 * @param selectionKey      规范化规格键
 * @param specificationText 规格展示文字
 * @param quantity          写入数量（等于订单数量，替换语义下不累加）
 * @param unitPrice         当前单价
 * @param orderedUnitPrice  订单快照单价，订单缺少该字段时为 {@code null}
 * @param lineAmount        当前单价 × 数量
 */
public record CartReorderLineVO(Long productId, String productName, String selectionKey,
                                String specificationText, Integer quantity, BigDecimal unitPrice,
                                BigDecimal orderedUnitPrice, BigDecimal lineAmount) {
}
