package com.hbue.ordering.cart.vo;

import java.math.BigDecimal;
import java.util.List;

/**
 * 再来一单的执行结果：本窗口购物车已被替换为"可售的那部分订单菜品"。
 *
 * <p>语义要点，前端与验收都必须按此理解：</p>
 * <ul>
 *   <li>这是**替换**，不是追加：返回成功后，本窗口购物车只包含 {@code added} 里的行，
 *       学生原先在该窗口选的菜已经不存在；</li>
 *   <li>{@code failed} 里的行**没有被加入**，购物车也不会为它们留位置；</li>
 *   <li>全部失败时不会调用写入：{@code added} 为空、{@code failed} 为全部行，
 *       且原购物车保持不动（这一点靠服务端执行顺序保证，不依赖前端）；</li>
 *   <li>{@code checkedAmount} 是本次写入行的当前金额合计，供前端直接展示，不参与结算。</li>
 * </ul>
 *
 * @param windowId         被替换的窗口
 * @param added            实际写入的行，数量=订单数量
 * @param failed           未能写入的行与原因
 * @param addedCount       写入行数
 * @param failedCount      失败行数
 * @param checkedAmount    写入行的当前金额合计
 * @param priceChangedCount 与订单快照单价不一致的行数，用于提示"价格有变动"
 */
public record CartReorderVO(Long windowId, List<CartReorderLineVO> added, List<CartReorderFailureVO> failed,
                            int addedCount, int failedCount, BigDecimal checkedAmount,
                            int priceChangedCount) {
}
