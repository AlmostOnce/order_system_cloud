package com.hbue.ordering.product.api.dto;

import lombok.Data;

import java.util.List;

/**
 * 宽松批量核价的请求体：一次提交同窗口下的多行菜品与规格，要求逐行给出结论。
 *
 * <p>与严格核价请求 {@link ProductQuoteRequest} 的区别只在语义，不在字段：
 * 严格核价对任何一行规格非法都整体返回 400，调用方拿不到"是哪一行坏了"；
 * 宽松核价允许部分行不可售，逐行返回结论与原因。</p>
 *
 * <p>因此这里刻意不复用 {@link ProductQuoteRequest}：那个类型带 {@code productIds} 旧协议，
 * 若本接口意外接受旧协议，会得到一堆"无规格"的行，掩盖调用方真正提交的规格；
 * 也不对它加 Bean 校验，参数合法性由商品服务逐行判定后作为结论返回，
 * 而不是整批 400——整批 400 会让调用方失去逐项提示的能力。</p>
 *
 * @author order-system
 * @date 2026-12-11
 */
@Data
public class ProductQuoteDiagnosticRequest {

    /**
     * 单次诊断允许的最大行数，与严格核价保持一致（{@link ProductQuoteRequest#MAX_PRODUCT_IDS}）。
     */
    public static final int MAX_LINES = ProductQuoteRequest.MAX_PRODUCT_IDS;

    /**
     * 菜品所属窗口 ID；为空的请求无法诊断，直接整体拒绝。
     */
    private Long windowId;

    /**
     * 待诊断的规格行；每行独立判定，顺序与响应保持一致。
     */
    private List<ProductQuoteDiagnosticItem> items;
}
