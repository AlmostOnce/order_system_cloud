package com.hbue.ordering.product.api.vo;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 宽松核价中一行的结论：可售则带权威价格，不可售则带稳定原因码与可读文案。
 *
 * <p>{@code selectionKey} 始终按请求的选项计算，不论该行是否可售。
 * 这是为了调用方能用"菜品 ID + 选择键"与自己的购物车行对齐，
 * 不必依赖响应顺序。</p>
 *
 * @param productId    菜品 ID，原样回传请求值
 * @param selectionKey 规范化选择键（升序选项以短横线连接，无规格为 {@code base}）；
 *                    请求行非法时也尽量返回可计算的键，无法计算时为空字符串
 * @param available    该行当前是否可下单
 * @param reason       不可售原因码；可售时为 {@code null}
 * @param reasonText   面向顾客的中文原因；可售时为 {@code null}
 * @param quote        可售时的权威核价快照（含当前单价、规格文字与结构化快照）；
 *                     不可售时为 {@code null}
 * @author order-system
 * @date 2026-12-11
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ProductQuoteDiagnosticLine(Long productId, String selectionKey, boolean available,
                                         ProductUnavailableReason reason, String reasonText,
                                         ProductQuoteVO quote) {
}
