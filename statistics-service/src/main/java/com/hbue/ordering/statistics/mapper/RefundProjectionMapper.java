package com.hbue.ordering.statistics.mapper;

import com.hbue.ordering.statistics.model.RefundEventDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 退款完成事件事实表的数据访问层。
 *
 * <p>只访问 statistics_db.statistics_refund_events：插入用 {@code INSERT IGNORE} 借助主键与
 * 唯一键原子判重，返回 0 表示该退款事件已存在，由服务层逐字段比对决定幂等吸收还是拒绝。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Mapper
public interface RefundProjectionMapper {

    /**
     * 以退款单主键与事件键双唯一约束原子判重，首次插入返回 1，已存在返回 0。
     *
     * <p>不更新既有行：退款事件只追加，重复消息是否安全由服务层比对后再确认。</p>
     *
     * @param event 待保存的退款事件事实
     * @return 1 表示首次写入，0 表示已存在
     */
    @Insert("""
            INSERT IGNORE INTO statistics_refund_events
                (refund_id, event_id, order_id, window_id, product_id, product_name, quantity, amount, refunded_at, event_version)
            VALUES (#{refundId}, #{eventId}, #{orderId}, #{windowId}, #{productId}, #{productName}, #{quantity}, #{amount}, #{refundedAt}, #{eventVersion})
            """)
    int insertIfAbsent(RefundEventDO event);

    /**
     * 按退款单主键读取已存事实，用于重复消息的逐字段一致性校验。
     *
     * @param refundId 退款单主键
     * @return 已存事实；不存在时返回 null
     */
    @Select("""
            SELECT refund_id, event_id, order_id, window_id, product_id, product_name, quantity, amount,
                   refunded_at, event_version, created_at
            FROM statistics_refund_events
            WHERE refund_id = #{refundId}
            """)
    RefundEventDO selectByRefundId(@Param("refundId") Long refundId);
}
