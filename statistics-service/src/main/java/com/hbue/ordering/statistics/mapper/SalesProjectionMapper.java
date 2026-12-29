package com.hbue.ordering.statistics.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.statistics.model.SalesEventDO;
import com.hbue.ordering.statistics.model.SalesEventItemDO;
import com.hbue.ordering.statistics.model.SalesProductTotalDO;
import com.hbue.ordering.statistics.model.SalesWindowTotalDO;
import org.apache.ibatis.annotations.*;

import java.util.List;

/**
 * 销量事实和汇总读模型的数据访问层。
 *
 * <p>所有写操作只访问 statistics_db；订单事实由上游消息/内部契约提供，本 Mapper 不连接其他服务数据库。</p>
 */
@Mapper
public interface SalesProjectionMapper extends BaseMapper<SalesEventDO> {
    /**
     * 以两个唯一键原子判重；返回0表示该订单事实已在本地保存。
     *
     * <p>同时保存应付金额快照，使经营报表无需回读订单库即可按档口聚合销售额。</p>
     */
    @Insert("""
            INSERT IGNORE INTO statistics_sales_events (event_id, order_id, window_id, paid_at, event_version, payable_amount, channel_code)
            VALUES (#{eventId}, #{orderId}, #{windowId}, #{paidAt}, #{eventVersion}, #{payableAmount}, #{channelCode})
            """)
    int insertEventIfAbsent(SalesEventDO event);

    /**
     * 查询既有事件供重复消息校验，避免同一稳定键携带不同事实时被静默吞掉。
     */
    @Select("SELECT event_id, order_id, window_id, paid_at, event_version, payable_amount, channel_code, created_at FROM statistics_sales_events WHERE event_id=#{eventId}")
    SalesEventDO selectEvent(@Param("eventId") String eventId);

    /**
     * 先把事件头写成功，再在同一事务内批量保存其全部菜品快照。
     */
    @Insert("""
            <script>
            INSERT INTO statistics_sales_event_items (event_id, item_id, product_id, product_name, quantity, line_amount)
            VALUES
            <foreach collection="items" item="item" separator=",">
              (#{item.eventId}, #{item.itemId}, #{item.productId}, #{item.productName}, #{item.quantity}, #{item.lineAmount})
            </foreach>
            </script>
            """)
    int insertEventItems(@Param("items") List<SalesEventItemDO> items);

    /**
     * 按事件顺序读取已存明细，用于验证重复消息的完整载荷一致。
     */
    @Select("SELECT event_id, item_id, product_id, product_name, quantity, line_amount FROM statistics_sales_event_items WHERE event_id=#{eventId} ORDER BY item_id")
    List<SalesEventItemDO> selectEventItems(@Param("eventId") String eventId);

    /**
     * 累加窗口周期份数；调用方仅在事件头首次插入时执行。
     */
    @Insert("""
            INSERT INTO statistics_sales_window_totals (period_type, period_key, window_id, paid_quantity)
            VALUES (#{periodType}, #{periodKey}, #{windowId}, #{quantity})
            ON DUPLICATE KEY UPDATE paid_quantity = paid_quantity + VALUES(paid_quantity)
            """)
    int addWindowTotal(@Param("periodType") String periodType, @Param("periodKey") String periodKey,
                       @Param("windowId") Long windowId, @Param("quantity") long quantity);

    /**
     * 累加菜品周期份数，并只让更晚的订单明细更新展示名称。
     */
    @Insert("""
            INSERT INTO statistics_sales_product_totals
                (period_type, period_key, window_id, product_id, product_name, latest_item_id, paid_quantity)
            VALUES (#{periodType}, #{periodKey}, #{windowId}, #{productId}, #{productName}, #{latestItemId}, #{quantity})
            ON DUPLICATE KEY UPDATE
                product_name = IF(VALUES(latest_item_id) > latest_item_id, VALUES(product_name), product_name),
                latest_item_id = GREATEST(latest_item_id, VALUES(latest_item_id)),
                paid_quantity = paid_quantity + VALUES(paid_quantity)
            """)
    int addProductTotal(@Param("periodType") String periodType, @Param("periodKey") String periodKey,
                        @Param("windowId") Long windowId, @Param("productId") Long productId,
                        @Param("productName") String productName, @Param("latestItemId") Long latestItemId,
                        @Param("quantity") long quantity);

    /**
     * 事件事实、明细及汇总已提交后递增版本，让缓存消费者发现有新的权威投影。
     */
    @Update("UPDATE statistics_sales_projection_meta SET version=version+1 WHERE projection_id=1")
    int incrementProjectionVersion();

    /**
     * 读取当前已提交投影版本，用于发现 Redis 是否落后于 MySQL。
     */
    @Select("SELECT version FROM statistics_sales_projection_meta WHERE projection_id=1")
    Long selectProjectionVersion();

    /**
     * Redis 丢失或版本落后时读取累计榜的完整权威汇总。
     */
    @Select("""
            SELECT period_type, period_key, window_id, product_id, product_name, latest_item_id, paid_quantity
            FROM statistics_sales_product_totals
            WHERE period_type='ALL' AND period_key='ALLTIME'
            ORDER BY product_id, window_id
            """)
    List<SalesProductTotalDO> selectAllTimeProductTotals();

    /**
     * 重建 Redis 订单去重集合时使用全部已持久化订单号。
     */
    @Select("SELECT order_id FROM statistics_sales_events ORDER BY order_id")
    List<Long> selectAllEventOrderIds();

    /**
     * 查询一个自然月内各窗口总份数；月份由服务按 Asia/Shanghai 计算后传入。
     */
    @Select("""
            SELECT window_id, paid_quantity
            FROM statistics_sales_window_totals
            WHERE period_type='MONTH' AND period_key=#{periodKey}
            ORDER BY window_id
            """)
    List<SalesWindowTotalDO> selectMonthlyWindowTotals(@Param("periodKey") String periodKey);

    /**
     * 查询单一窗口的月汇总，避免点餐页读取全部窗口后再在 Java 层筛选。
     */
    @Select("SELECT window_id, paid_quantity FROM statistics_sales_window_totals WHERE period_type='MONTH' AND period_key=#{periodKey} AND window_id=#{windowId}")
    SalesWindowTotalDO selectMonthlyWindowTotal(@Param("periodKey") String periodKey, @Param("windowId") Long windowId);

    /**
     * 查询一个窗口当前自然月的菜品份数，只返回确实有销量的菜品。
     */
    @Select("""
            SELECT window_id, product_id, product_name, latest_item_id, paid_quantity
            FROM statistics_sales_product_totals
            WHERE period_type='MONTH' AND period_key=#{periodKey} AND window_id=#{windowId}
            ORDER BY paid_quantity DESC, product_id ASC
            """)
    List<SalesProductTotalDO> selectMonthlyProductTotals(@Param("periodKey") String periodKey,
                                                         @Param("windowId") Long windowId);

    /**
     * 按周期查询全站菜品销量榜，供学生端月榜（MONTH）和周榜（WEEK）共用。
     *
     * <p>只读 MySQL 权威周期汇总：同一菜品在不同窗口分别成行，份数降序排列；份数相同时再按
     * 菜品编号、窗口编号升序兜底，保证相同数据每次返回的名次顺序稳定。结果限定为调用方给定的
     * period_type 与 period_key 且排除零销量行；periodType/periodKey/limit 均通过预编译参数绑定，
     * 不拼接业务值。</p>
     *
     * @param periodType 汇总周期：MONTH 自然月或 WEEK 自然周
     * @param periodKey  周期键：YYYY-MM 或 YYYY-Www，由服务端按 Asia/Shanghai 计算
     * @param limit      返回条数上限，调用方已保证在 1 到 100 之间
     * @return 按已支付份数降序排列的菜品周期汇总行
     */
    @Select("""
            SELECT window_id, product_id, product_name, latest_item_id, paid_quantity, updated_at
            FROM statistics_sales_product_totals
            WHERE period_type=#{periodType} AND period_key=#{periodKey} AND paid_quantity > 0
            ORDER BY paid_quantity DESC, product_id ASC, window_id ASC
            LIMIT #{limit}
            """)
    List<SalesProductTotalDO> selectPeriodRankedProductTotals(@Param("periodType") String periodType,
                                                             @Param("periodKey") String periodKey,
                                                             @Param("limit") int limit);
}
