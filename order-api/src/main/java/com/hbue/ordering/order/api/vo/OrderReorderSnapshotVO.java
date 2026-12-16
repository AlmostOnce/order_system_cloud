package com.hbue.ordering.order.api.vo;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * 再来一单读取"本人某一笔订单"的只读投影，复用 {@code GET /orders/{orderId}} 的详情响应。
 *
 * <p>用途单一：把历史订单还原成购物车条目。因此只取四类字段——
 * 订单归属窗口（决定写入哪一份窗口购物车）、订单状态（决定是否允许再来一单）、
 * 购买明细（决定写入什么）、以及明细快照价（用于提示价格变动）。</p>
 *
 * <p>归属与越权由订单服务负责：该详情接口对非本人订单统一返回 404，调用方必须透传当前用户的
 * Bearer Token，不得以内部请求绕过。本投影只做字段裁剪，不承担鉴权。</p>
 *
 * <p>与 {@link OrderReviewSnapshotVO} 形状同构（{@code orderId/windowId/status/items}），
 * 区别只在明细字段更宽。之所以另开一个类型：评价链路只需要"买过什么"，不需要单价与名称，
 * 混用会让两个场景的字段需求互相牵制。</p>
 *
 * @param orderId  订单 ID
 * @param windowId 订单所属窗口，替换写入时只用这个窗口的购物车分区
 * @param status   订单状态原值（如 {@code PENDING_PAYMENT}、{@code COMPLETED}），由调用方判定是否允许
 * @param items    订单明细快照；可能为空（历史异常数据），调用方需按空明细拒绝
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderReorderSnapshotVO(Long orderId, Long windowId, String status,
                                     List<OrderReorderItem> items) {
}
