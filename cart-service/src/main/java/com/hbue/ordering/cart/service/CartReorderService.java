package com.hbue.ordering.cart.service;

import com.hbue.ordering.cart.dto.request.CartReorderRequest;
import com.hbue.ordering.cart.vo.CartReorderVO;
import com.hbue.ordering.cart.vo.CartRestoreResultVO;

/**
 * 再来一单契约：把一笔历史订单的菜品替换进对应窗口的购物车。
 *
 * <p>与普通加购分离的原因有三：</p>
 * <ul>
 *   <li>它是**替换**语义（清空本窗口再写入），普通加购是累加，混在一个方法里迟早改错；</li>
 *   <li>它需要读取订单快照，跨入了订单服务的数据边界；</li>
 *   <li>它有独立的幂等与"替换确认"规则，放在购物车主服务里会让主服务继续膨胀。</li>
 * </ul>
 *
 * @author order-system
 * @date 2026-12-11
 */
public interface CartReorderService {

    /**
     * 读取订单快照并替换当前用户在该窗口的购物车。
     *
     * <p>执行顺序是固定的，顺序本身就是正确性的一部分：</p>
     * <ol>
     *   <li>幂等闸门：同 {@code requestId} 的重复提交直接返回上一次结果，不重复清空/写入；</li>
     *   <li>读订单、校验状态（待支付拒绝）；</li>
     *   <li>逐行核价，得到"哪些菜现在还能买"；</li>
     *   <li>可售行为零 → 直接返回失败结果，<b>购物车一个字节都不动</b>；</li>
     *   <li>本窗口购物车非空且未确认 → {@code CART_409_06}，同样不写入；</li>
     *   <li>单脚本内完成"删本窗口旧行 + 写新行"。</li>
     * </ol>
     *
     * @param userId  已验签 JWT 提取的用户 ID
     * @param orderId 当前用户自己的订单 ID，归属由订单服务校验
     * @param request 动作标识与替换确认
     * @return 写入与失败明细
     * @throws com.hbue.ordering.common.core.exception.BusinessException
     *         订单不存在/不归属、状态不允许、窗口停业、购物车需确认替换、依赖不可用时抛出
     */
    CartReorderVO reorder(Long userId, Long orderId, CartReorderRequest request);

    /**
     * 订单因超时未支付被取消后，把订单菜品回灌到对应窗口的购物车。
     *
     * <p>与 {@link #reorder} 的差别是"不覆盖"：学生可能在等待期间已经重新挑了菜，
     * 自动回灌若按替换语义执行就会删掉他新加的内容，因此只有本窗口购物车为空时才写入，
     * 非空时直接跳过并返回原因。这个判空同时承担幂等作用——MQ 与兜底扫描同时触发同一单时，
     * 第二次调用看到的是第一次写入的结果，不会再写一遍。</p>
     *
     * <p>回灌只复用订单快照里的菜品与规格，价格一律取商品服务当前核价；
     * 已下架或规格失效的行跳过，不把失效菜品塞回购物车。</p>
     *
     * <p>本方法不抛业务异常：调用方是关单流程，回灌失败不能影响已提交的取消结果。</p>
     *
     * @param userId  订单所属用户 ID，由订单服务在内部调用中传入
     * @param orderId 已取消的订单 ID
     * @return 回灌结果，包含是否写入与跳过原因
     */
    CartRestoreResultVO restoreAfterCancel(Long userId, Long orderId);
}
