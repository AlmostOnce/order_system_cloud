package com.hbue.ordering.order.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.order.feign.CartRestoreClient;
import com.hbue.ordering.order.mapper.OrderMapper;
import com.hbue.ordering.order.model.OrderDO;
import com.hbue.ordering.order.service.OrderService;
import com.hbue.ordering.order.service.OrderTimeoutService;
import com.hbue.ordering.order.util.OrderPaymentDeadline;
import com.hbue.ordering.order.vo.CartRestoreVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 订单支付超时判定与关单入口的实现。
 *
 * <p>判定与关单分离：先用只读查询确认状态与截止时间，再委派 {@link OrderService#cancelExpiredOrder}
 * 经 Spring 代理进入既有 Seata 全局事务，从而复用库存回补与优惠券释放逻辑，不在本类重复实现补偿。</p>
 *
 * <p>未到截止时间或订单尚不可见时抛异常而不是返回成功：异常让 Broker 延迟重投，
 * 返回成功会让消息被确认而订单永远不被关单。</p>
 *
 * <p>本类同时是超时关单的唯一入口，MQ 延迟消息与数据库兜底扫描都走 {@link #expire(Long)}，
 * 保证两条链路复用同一套判定、回补与回灌逻辑，不会出现口径分叉。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 *
 * @author order-system
 * @date 2026-10-18
 */
@Service
public class OrderTimeoutServiceImpl extends ServiceImpl<OrderMapper, OrderDO> implements OrderTimeoutService {

    /**
     * 日志对象：回灌失败只记录动作与订单号，不打印订单内容或令牌。
     */
    private static final Logger log = LoggerFactory.getLogger(OrderTimeoutServiceImpl.class);

    /**
     * 超时判定所需的只读订单查询。
     */
    private final OrderMapper mapper;

    /**
     * 关单业务入口，必须通过它进入全局事务。
     */
    private final OrderService orders;

    /**
     * 关单成功后回灌购物车的内部客户端。
     */
    private final CartRestoreClient carts;

    /**
     * 服务间共享内部令牌。
     */
    private final String internalScopeToken;

    /**
     * 创建超时服务。
     *
     * @param mapper             订单查询
     * @param orders             关单业务入口
     * @param carts              购物车回灌客户端
     * @param internalScopeToken 服务间共享内部令牌
     */
    public OrderTimeoutServiceImpl(OrderMapper mapper, OrderService orders, CartRestoreClient carts,
                                   @Value("${internal.scope.token:}") String internalScopeToken) {
        this.mapper = mapper;
        this.orders = orders;
        this.carts = carts;
        this.internalScopeToken = internalScopeToken;
    }

    /**
     * 处理一条超时事件：仅在订单仍待支付且已过截止时刻时关单。
     *
     * @param id 订单主键
     */
    @Override
    public void expire(Long id) {
        if (id == null || id <= 0) throw new IllegalArgumentException("无效超时事件");
        var order = mapper.selectById(id);
        if (order == null) throw new IllegalStateException("超时事件对应订单尚不可见");
        if (!"待支付".equals(order.getStatus())) return;
        if (System.currentTimeMillis() < OrderPaymentDeadline.epochMillis(order))
            throw new IllegalStateException("订单尚未到支付截止时间，等待重试");
        // 经Spring代理进入现有Seata事务；不自行伪造登录态、不绕过库存回补。
        orders.cancelExpiredOrder(id);
        // 回灌必须发生在全局事务提交之后：购物车服务不参与 Seata，放进事务里既无法回滚，
        // 又会让一次购物车故障把已经成立的关单一起回滚。这里失败只记日志。
        restoreCart(order);
    }

    /**
     * 关单成功后把菜品回灌到购物车。
     *
     * <p>回灌是补偿动作：学生没在窗口内付款，库存与券都已回滚，但下单时清空的购物车不会自己回来。
     * 只对超时取消触发，学生主动取消仍按原产品语义处理（不自动回灌）。</p>
     *
     * <p>任何失败都只记录告警：此时关单已经提交，回灌失败不影响取消结果，也不能重试整条关单。</p>
     *
     * @param order 已取消的订单快照
     */
    private void restoreCart(OrderDO order) {
        if (order.getUserId() == null) return;
        try {
            ApiResponse<CartRestoreVO> response = carts.restore(order.getUserId(), order.getOrderId(), internalScopeToken);
            if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
                log.warn("超时关单回灌购物车未确认：orderId={}", order.getOrderId());
                return;
            }
            CartRestoreVO result = response.getData();
            if (result != null && !result.applied()) {
                // 购物车非空、窗口停业、菜品全部下架都属于正常跳过，不是错误。
                log.info("超时关单未回灌购物车：orderId={}，原因={}", order.getOrderId(), result.reason());
            }
        } catch (RuntimeException exception) {
            log.warn("超时关单回灌购物车失败：orderId={}", order.getOrderId(), exception);
        }
    }

    /**
     * 计算距离支付截止还剩多少毫秒。
     *
     * @param id 订单主键
     * @return 剩余毫秒数，非待支付或已超时返回 0
     */
    @Override
    public long remainingMillis(Long id) {
        if (id == null || id <= 0) throw new IllegalArgumentException("无效订单编号");
        var order = mapper.selectById(id);
        if (order == null) throw new IllegalStateException("订单尚不可见");
        return "待支付".equals(order.getStatus()) ? Math.max(0, OrderPaymentDeadline.epochMillis(order) - System.currentTimeMillis()) : 0;
    }
}
