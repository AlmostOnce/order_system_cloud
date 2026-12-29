package com.hbue.ordering.order.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.order.model.OrderDO;
import com.hbue.ordering.order.model.OrderItemDO;

import java.util.List;

/**
 * 订单及其明细的原子持久化服务接口。
 *
 * <p>封装需要明确事务边界的订单写操作，避免业务编排分别写订单头和明细造成部分提交；
 * 本接口只保证订单服务本地数据库写入原子性，不负责商品核价、用户授权或跨服务事务。</p>
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 *
 * @author order-system
 * @date 2026-09-28
 */
public interface OrderPersistenceService extends IService<OrderDO> {
    String ensurePickupCode(Long orderId, Long userId);

    boolean completeWithPickupCode(Long orderId, Integer expectedVersion, String code);

    /**
     * 在同一数据库事务内保存订单头和全部菜品快照。
     *
     * @param order 订单数据
     * @param items 订单菜品快照
     * @return 写入主键后的订单对象
     * @throws com.hbue.ordering.common.core.exception.BusinessException 任一订单或明细插入失败时抛出并回滚事务
     */
    OrderDO saveOrderWithItems(
            OrderDO order,
            List<OrderItemDO> items
    );

    /**
     * 在本地事务内固化券使用信息及逐行优惠分摊；任一明细未命中条件都回滚整组快照。
     * 调用方应在下单 Seata 全局事务中使用，保证优惠券远程锁定与订单金额共同提交或回滚。
     */
    void applyCouponSnapshot(OrderDO order, List<OrderItemDO> items);

    /**
     * 仅当订单状态和版本号都未变化时更新状态。
     *
     * @param orderId         订单 ID
     * @param expectedStatus  读取时的原状态
     * @param expectedVersion 读取时的版本号
     * @param targetStatus    目标状态
     * @return 更新成功时返回 true；状态或版本已变化时返回 false
     */
    boolean updateStatusIfUnchanged(
            Long orderId,
            String expectedStatus,
            Integer expectedVersion,
            String targetStatus
    );

    /**
     * 支付确认专用事务：原子更新订单状态与 paid_at，并写入销量、状态通知及优惠券核销 outbox。
     *
     * @param orderId         订单主键
     * @param expectedVersion 支付服务回调前读取的订单版本
     * @param paidAt          支付数据库确认的真实成功时间
     * @return 只有待支付状态和版本匹配的请求返回 true
     */
    boolean markPaidIfUnchanged(Long orderId, Integer expectedVersion, java.time.LocalDateTime paidAt);

    /**
     * 支付确认专用事务（携带支付渠道快照）。
     *
     * <p>与三参数版本行为一致，额外把支付服务持久化的渠道编码写入订单快照列
     * {@code pay_channel}，供销量事件 V4 与渠道分布统计使用。渠道只做规范化与长度校验，
     * 不参与状态机判断；任一后续 outbox 写入失败时与状态更新一起回滚。</p>
     *
     * @param orderId         订单主键
     * @param expectedVersion 支付服务回调前读取的订单版本
     * @param paidAt          支付数据库确认的真实成功时间
     * @param channelCode     支付渠道编码快照，可为空；非空时长度不超过 32
     * @return 只有待支付状态和版本匹配的请求返回 true
     */
    boolean markPaidIfUnchanged(Long orderId, Integer expectedVersion, java.time.LocalDateTime paidAt,
                                String channelCode);
}
