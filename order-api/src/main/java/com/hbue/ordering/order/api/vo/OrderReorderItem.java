package com.hbue.ordering.order.api.vo;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;

/**
 * 再来一单读取订单明细时的只读投影，一行对应订单里的一条购买记录。
 *
 * <p>为什么单独定义而不复用 {@link OrderPurchasedItemVO}：那个投影是 record，增加组件会改变
 * canonical 构造器签名，购物车清理与评价校验两条既有链路（{@code CartCleanupServiceImpl}、
 * {@code PurchaseVerifier}）及其测试都要跟着改；而它们并不需要单价与菜品名称。
 * 本投影只服务于"把历史订单还原成购物车条目"这一个场景。</p>
 *
 * <p>字段取值都来自订单下单时保存的快照，不是当前商品目录：单价是历史成交价，名称是历史名称。
 * 调用方不得把这里的金额当作现价使用，现价必须由商品服务重新核价。</p>
 *
 * @param productId    订单里购买的商品 ID
 * @param quantity     订单里购买的数量
 * @param selectionKey 订单里保存的规格组合键；无规格为 {@code base}
 * @param unitPrice    订单快照单价，仅用于与当前价对比展示"价格有变动"
 * @param productName  订单快照里的菜品名称，用于失败项展示可读名称
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderReorderItem(Long productId, Integer quantity, String selectionKey,
                               BigDecimal unitPrice, String productName) {

    /**
     * 兼容缺少规格字段的旧版订单响应：旧数据没有规格信息时按无规格处理。
     */
    public OrderReorderItem {
        if (selectionKey == null || selectionKey.isBlank()) {
            selectionKey = "base";
        }
    }
}
