package com.hbue.ordering.product.api.dto;

import com.hbue.ordering.product.api.vo.ProductQuoteDiagnosticLine;

import java.util.List;

/**
 * 宽松批量核价的响应：窗口状态 + 与请求逐行对应的结论列表。
 *
 * <p>调用方约定：</p>
 * <ul>
 *   <li>{@code windowActive=false} 时所有行都是 {@code WINDOW_INACTIVE}，
 *       调用方应整体中止（例如提示"该窗口已停业"），不要按部分失败处理；</li>
 *   <li>{@code lines} 与请求行数一致、顺序一致，便于调用方按下标合并；
 *       但调用方仍应以 {@code productId + selectionKey} 对齐，避免依赖顺序；</li>
 *   <li>本接口不做整批拒绝：任何一行的问题只影响该行。</li>
 * </ul>
 *
 * @param windowActive 请求窗口当前是否可下单
 * @param lines        逐行结论
 * @author order-system
 * @date 2026-12-11
 */
public record ProductQuoteDiagnosticResponse(boolean windowActive, List<ProductQuoteDiagnosticLine> lines) {
}
