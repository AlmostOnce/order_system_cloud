package com.hbue.ordering.order.vo;

/**
 * 购物车回灌结果（订单服务侧视图）。
 *
 * <p>字段与购物车服务 {@code CartRestoreResultVO} 一一对应。订单服务不复用购物车的 VO 类型，
 * 避免为了一个返回值把购物车服务的实现依赖引进订单服务；只按接口契约保留需要的字段。</p>
 *
 * @param windowId      订单所属窗口
 * @param restoredCount 实际写回购物车的行数
 * @param skippedCount  未能写回的行数（菜品下架、规格失效等）
 * @param applied       是否真的改动了购物车
 * @param reason        未改动时的原因
 */
public record CartRestoreVO(Long windowId, int restoredCount, int skippedCount,
                            boolean applied, String reason) {
}
