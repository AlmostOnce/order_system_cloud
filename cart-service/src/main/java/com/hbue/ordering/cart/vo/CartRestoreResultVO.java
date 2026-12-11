package com.hbue.ordering.cart.vo;

/**
 * 超时关单后的购物车回灌结果。
 *
 * <p>这个结果只用于服务间调用与日志，不面向学生界面：回灌是关单的附属动作，
 * 失败不能反向影响关单结果，因此这里用"是否实际写入 + 跳过原因"表达，不抛业务异常。</p>
 *
 * <p>字段语义：</p>
 * <ul>
 *   <li>{@code applied=false} 表示购物车没有被改动，{@code reason} 说明为什么跳过；</li>
 *   <li>{@code restoredCount} 是实际写回的行数，{@code skippedCount} 是菜已下架等原因没写回的行数；</li>
 *   <li>已写入的行与订单数量一致，价格取商品服务当前核价，不沿用订单快照单价。</li>
 * </ul>
 *
 * @param windowId      订单所属窗口
 * @param restoredCount 实际写回购物车的行数
 * @param skippedCount  未能写回的行数
 * @param applied       是否真的改动了购物车
 * @param reason        未改动时的原因，供日志排查
 */
public record CartRestoreResultVO(Long windowId, int restoredCount, int skippedCount,
                                  boolean applied, String reason) {
}
