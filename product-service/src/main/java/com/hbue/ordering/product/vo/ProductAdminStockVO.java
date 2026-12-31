package com.hbue.ordering.product.vo;

/**
 * 管理端菜品库存视图。
 *
 * <p>按档口返回全部菜品（含未配置库存的菜品），用于管理端库存列展示与调整后回填。
 * {@code configured=false} 表示库存服务尚无该菜品库存记录，页面展示未配置，
 * 店主首次设置后转为已配置；库存为 0 仅表示售罄，不联动菜品上下架状态。</p>
 *
 * @param productId    菜品 ID
 * @param windowId     所属档口 ID
 * @param productName  菜品名称
 * @param saleStatus   售卖状态：1 在售，0 下架
 * @param stockId      库存记录 ID；未配置时为 null
 * @param totalQty     库存总量基线；未配置时为 null
 * @param availableQty 当前可售数量；未配置时为 null
 * @param configured   是否已配置库存记录
 * @author order-system
 * @date 2026-12-30
 */
public record ProductAdminStockVO(
        Long productId,
        Long windowId,
        String productName,
        Integer saleStatus,
        Long stockId,
        Integer totalQty,
        Integer availableQty,
        boolean configured
) {
}
