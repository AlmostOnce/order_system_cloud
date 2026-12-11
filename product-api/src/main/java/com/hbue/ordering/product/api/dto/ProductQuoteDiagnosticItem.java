package com.hbue.ordering.product.api.dto;

import lombok.Data;

import java.util.List;

/**
 * 宽松核价请求里的单行：一个菜品 + 一组已选规格选项。
 *
 * <p>不加 Bean 校验是刻意的：行内字段非法本身就应当是这一行的"结论"，
 * 由商品服务判定为 {@code SPEC_INVALID} 返回；若在控制器层抛 400，
 * 整批请求失败，调用方就无法告诉顾客"其他几道菜还能加"。</p>
 *
 * @author order-system
 * @date 2026-12-11
 */
@Data
public class ProductQuoteDiagnosticItem {

    /**
     * 菜品 ID；为空或非正数时该行判为规格无效，不影响其他行。
     */
    private Long productId;

    /**
     * 已选规格选项 ID；允许为空数组（无规格菜品），上限与严格核价一致为 10 项。
     */
    private List<Long> selectedOptionIds;
}
