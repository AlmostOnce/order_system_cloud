package com.hbue.ordering.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.payment.model.PaymentDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;

/**
 * 支付单专用数据访问接口。
 *
 * <p>继承 MyBatis-Plus 基础 CRUD，并补充支付单号查询、活动支付单查询和带状态条件的原子更新。
 * 条件更新是支付回调幂等控制的一部分；本 Mapper 不负责渠道验签、金额业务校验或订单服务调用。</p>
 *
 * @author order-system
 * @date 2026-10-12
 */
@Mapper
public interface PaymentMapper extends BaseMapper<PaymentDO> {

    /**
     * 按业务支付单号查询支付单。
     *
     * @param paymentNo 业务支付单号
     * @return 支付单；不存在时返回 null
     */
    @Select("""
            SELECT *
            FROM payments
            WHERE payment_no = #{paymentNo}
            LIMIT 1
            """)
    PaymentDO selectByPaymentNo(
            @Param("paymentNo") String paymentNo
    );

    /**
     * 查询订单当前进行中（CREATED）的支付单。
     *
     * @param orderId 订单 ID
     * @return 进行中的支付单；不存在时返回 null
     */
    @Select("""
            SELECT *
            FROM payments
            WHERE order_id = #{orderId}
              AND status = 'CREATED'
            LIMIT 1
            """)
    PaymentDO selectActiveByOrderId(
            @Param("orderId") Long orderId
    );

    /**
     * 查询订单最近创建的支付单。
     *
     * @param orderId 订单 ID
     * @return 最近的支付单；不存在时返回 null
     */
    @Select("""
            SELECT *
            FROM payments
            WHERE order_id = #{orderId}
            ORDER BY payment_id DESC
            LIMIT 1
            """)
    PaymentDO selectLatestByOrderId(
            @Param("orderId") Long orderId
    );

    /**
     * 无条件累计回调次数，用于观察渠道重放行为。
     *
     * @param paymentNo 业务支付单号
     * @return 更新行数
     */
    @Update("""
            UPDATE payments
            SET notify_count = notify_count + 1,
                last_notify_at = CURRENT_TIMESTAMP
            WHERE payment_no = #{paymentNo}
            """)
    int touchNotify(
            @Param("paymentNo") String paymentNo
    );

    /**
     * 仅当支付单仍为 CREATED 时标记支付成功（幂等核心）。
     *
     * <p>更新行数为 0 说明并发回调已有赢家或支付单已终态，
     * 调用方必须回读状态判断，不得重复推进订单。</p>
     *
     * @param paymentNo      业务支付单号
     * @param paidAmount     实收金额
     * @param channelTradeNo 渠道交易号
     * @return 更新行数；条件不满足时返回 0
     */
    @Update("""
            UPDATE payments
            SET status = 'SUCCESS',
                paid_amount = #{paidAmount},
                channel_trade_no = #{channelTradeNo},
                success_time = CURRENT_TIMESTAMP,
                updated_at = CURRENT_TIMESTAMP
            WHERE payment_no = #{paymentNo}
              AND status = 'CREATED'
            """)
    int markSuccessIfCreated(
            @Param("paymentNo") String paymentNo,
            @Param("paidAmount") BigDecimal paidAmount,
            @Param("channelTradeNo") String channelTradeNo
    );

    /**
     * 仅当支付单仍为 CREATED 时标记支付失败。
     *
     * @param paymentNo  业务支付单号
     * @param failReason 失败原因
     * @return 更新行数；条件不满足时返回 0
     */
    @Update("""
            UPDATE payments
            SET status = 'FAILED',
                fail_reason = #{failReason},
                updated_at = CURRENT_TIMESTAMP
            WHERE payment_no = #{paymentNo}
              AND status = 'CREATED'
            """)
    int markFailedIfCreated(
            @Param("paymentNo") String paymentNo,
            @Param("failReason") String failReason
    );

    /**
     * 查询订单的全部支付单，供管理端只读核对使用。
     *
     * <p>按创建时间升序返回，同一订单可能因换渠道或重试产生多笔支付单，
     * 管理端需要看到全部尝试而不是只看最后一笔。显式列出列名，
     * 避免把虚拟列 active_flag 一并查出。</p>
     *
     * @param orderId 订单 ID
     * @return 支付单列表；该订单没有支付单时返回空列表
     */
    @Select("""
            SELECT payment_id, payment_no, order_id, order_no, channel_code, amount, paid_amount,
                   channel_trade_no, status, fail_reason, notify_count, last_notify_at, success_time,
                   created_at, updated_at
            FROM payments
            WHERE order_id = #{orderId}
            ORDER BY created_at ASC, payment_id ASC
            """)
    java.util.List<PaymentDO> selectAdminListByOrderId(@Param("orderId") Long orderId);

    @Select("SELECT * FROM payments WHERE order_id=#{id} ORDER BY payment_id")
    java.util.List<PaymentDO> selectAllByOrderId(@Param("id") Long id);

    @Update("UPDATE payments SET status='CLOSED',updated_at=CURRENT_TIMESTAMP WHERE payment_no=#{no} AND status='CREATED'")
    int closeIfCreated(@Param("no") String no);

    @Select("SELECT * FROM payments WHERE order_id=#{id} AND status='SUCCESS' ORDER BY payment_id LIMIT 1")
    PaymentDO selectSuccessByOrderId(@Param("id") Long id);
}
