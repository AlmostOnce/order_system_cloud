package com.hbue.ordering.order.mapper;

import com.hbue.ordering.order.refund.RefundOutboxRow;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 退款事件 outbox 的数据访问层。
 *
 * <p>与销量事件 outbox 同构：本地事务只负责写入，发布器以「扫描 → 原子占租约 → 同步发送 →
 * 标记已发布 / 退避重试」保证至少一次投递；唯一键 refund_id 使重复退款确认不会写入第二条事件。</p>
 *
 * @author order-system
 * @date 2026-12-29
 */
@Mapper
public interface RefundOutboxMapper {

    /**
     * 保存一条退款完成事件。
     *
     * <p>event_id 主键与 refund_id 唯一键双重约束；同一退款重复确认时返回 0 行并触发唯一键异常，
     * 由调用方事务回滚或上层幂等分支处理，不允许同一退款写入两条事件。</p>
     *
     * @param eventId 稳定事件键
     * @param refundId 退款主键
     * @param payload JSON 载荷
     * @return 插入行数
     */
    @Insert("""
            INSERT INTO order_refund_outbox(event_id, refund_id, payload)
            VALUES (#{eventId}, #{refundId}, #{payload})
            """)
    int insert(@Param("eventId") String eventId, @Param("refundId") Long refundId, @Param("payload") String payload);

    /**
     * 扫描有界待发送事件，按下次尝试时间与事件键排序。
     *
     * @return 待发布行，最多 50 条
     */
    @Select("""
            SELECT event_id, refund_id, payload FROM order_refund_outbox
            WHERE published_at IS NULL AND next_attempt_at <= CURRENT_TIMESTAMP
            ORDER BY next_attempt_at, event_id LIMIT 50
            """)
    List<RefundOutboxRow> pending();

    /**
     * 原子领取一条待发事件的租约。
     *
     * <p>把 next_attempt_at 推进到未来并以前置条件「仍未发布且租约已到期」作为 CAS 谓词，
     * 多实例同一轮扫到同一行时只有一个实例能拿到 1，其余实例放弃本次发送；租约到期后
     * 未标记发布的行可被其他实例重新领取，消息保持至少一次投递。</p>
     *
     * @param eventId 事件键
     * @param seconds 租约秒数，必须大于一次同步发送的最长耗时
     * @return 1 表示获得租约，0 表示已被领取或已发布
     */
    @Update("""
            UPDATE order_refund_outbox
            SET next_attempt_at = TIMESTAMPADD(SECOND, #{seconds}, CURRENT_TIMESTAMP)
            WHERE event_id = #{eventId} AND published_at IS NULL AND next_attempt_at <= CURRENT_TIMESTAMP
            """)
    int lease(@Param("eventId") String eventId, @Param("seconds") int seconds);

    /**
     * Broker 确认后标记已发布。
     *
     * @param eventId 事件键
     * @return 更新行数；0 表示已被其他实例标记
     */
    @Update("""
            UPDATE order_refund_outbox SET published_at = CURRENT_TIMESTAMP, last_error = NULL
            WHERE event_id = #{eventId} AND published_at IS NULL
            """)
    int markPublished(@Param("eventId") String eventId);

    /**
     * 发送失败或确认失败时按指数退避（上限 300 秒）安排下次重试。
     *
     * @param eventId 事件键
     * @param error   失败原因摘要，仅用于排查
     * @return 更新行数
     */
    @Update("""
            UPDATE order_refund_outbox
            SET next_attempt_at = TIMESTAMPADD(SECOND, LEAST(300, POW(2, LEAST(attempts, 8))), CURRENT_TIMESTAMP),
                attempts = attempts + 1, last_error = #{error}
            WHERE event_id = #{eventId} AND published_at IS NULL
            """)
    int retryLater(@Param("eventId") String eventId, @Param("error") String error);
}
