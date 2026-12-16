package com.hbue.ordering.cart.vo;

import java.math.BigDecimal;

/**
 * 再来一单中未能写入购物车的一行，带稳定错误码与可读原因。
 *
 * <p>{@code productName} 优先取订单快照名称：菜品下架后商品服务不再返回名称，
 * 但学生需要看到"是哪道菜没加上"，不能只显示一个菜品 ID。</p>
 *
 * @param productId   菜品 ID
 * @param productName 订单快照里的菜品名称，可能为空
 * @param quantity    订单里的数量
 * @param code        稳定错误码，取值与购物车错误码体系一致
 * @param message     面向学生的中文原因
 */
public record CartReorderFailureVO(Long productId, String productName, Integer quantity,
                                   String code, String message) {
}
