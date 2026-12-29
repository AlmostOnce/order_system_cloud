package com.hbue.ordering.statistics.vo;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端菜品销量排行响应。
 *
 * <p>统计区间内已支付订单的菜品原始购买份数，退款不冲减，口径与学生端销量榜一致。
 * 支持两种排序：{@code quantity}（默认，份数降序、菜品与档口主键升序）与
 * {@code amount}（行金额合计降序、份数降序、菜品与档口主键升序），两种排序结果都稳定。</p>
 *
 * <p>{@code amountComplete} 表示区间内是否所有已支付明细都带有行金额（V4 事件或迁移回填）。
 * 历史事件可能缺少行金额，此时按销售额排序仍可返回，但前端必须提示「部分历史订单无明细金额」，
 * 不能用缺失当 0 冒充完整数据。</p>
 *
 * <p>不包含订单、用户或支付明细；菜名与档口名称均来自统计快照与商品服务补全，
 * 缺失时为 null 由前端兜底展示。</p>
 *
 * @param from           区间起点（含）
 * @param to             区间终点（不含）
 * @param windowId       请求指定的单档口；按范围汇总时为 null
 * @param items          排行条目，按请求的排序口径排列
 * @param amountComplete 区间内所有明细是否都具备行金额
 * @author order-system
 * @date 2026-12-29
 */
public record AdminProductRankingVO(
        LocalDateTime from,
        LocalDateTime to,
        Long windowId,
        List<Item> items,
        boolean amountComplete
) {
    /**
     * 排行中的一条菜品记录。
     *
     * @param productId    菜品 ID 快照
     * @param productName  区间内最近一笔支付明细的菜名快照；缺失时为 null
     * @param windowId     所属档口 ID
     * @param windowName   档口名称；商品服务暂不可用时为 null
     * @param paidQuantity 区间内原始购买份数
     * @param grossAmount  区间内明细行金额合计；缺失行金额的历史明细不计入
     */
    public record Item(
            Long productId,
            String productName,
            Long windowId,
            String windowName,
            long paidQuantity,
            BigDecimal grossAmount
    ) {
    }
}
