package com.hbue.ordering.statistics.mapper;

import com.hbue.ordering.statistics.model.SalesTrendPointDO;
import com.hbue.ordering.statistics.model.WindowSalesAggregate;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端经营报表的数据访问层。
 *
 * <p>只读取统计服务自有的已支付事实表，不连接订单库或支付库：销售额来自
 * {@code statistics_sales_events.payable_amount}，份数来自
 * {@code statistics_sales_event_items.quantity}，两者都以首次支付时间归属区间。</p>
 *
 * <p>金额与份数分两条聚合查询执行，避免订单头与明细连接后金额被按明细行重复累计。
 * {@code windowIds} 为 null 表示全平台不限档口；非 null 时由服务层按操作者范围生成，
 * 绝不能接受客户端直接传入。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@Mapper
public interface AdminSalesReportMapper {

    /**
     * 按档口聚合区间内的已支付订单数与应付金额。
     *
     * <p>口径与订单服务一致：以首次支付时间落入区间为准，退款不冲减历史销售额，
     * 因此不按订单状态过滤。结果按金额降序，前端表格直接按此顺序展示。</p>
     *
     * @param from      统计区间起点（含）
     * @param to        统计区间终点（不含）
     * @param windowIds 允许统计的档口集合；null 表示全平台
     * @return 每个档口的订单数与金额
     */
    @Select("""
            <script>
            SELECT e.window_id AS windowId,
                   COUNT(*) AS orderCount,
                   COALESCE(SUM(e.payable_amount), 0) AS grossAmount
            FROM statistics_sales_events e
            WHERE e.paid_at &gt;= #{from}
              AND e.paid_at &lt; #{to}
            <if test="windowIds != null">
              AND e.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            GROUP BY e.window_id
            ORDER BY grossAmount DESC, e.window_id ASC
            </script>
            """)
    List<WindowSalesAggregate> selectSalesByWindow(
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("windowIds") List<Long> windowIds
    );

    /**
     * 按档口聚合区间内已支付订单的菜品原始购买份数。
     *
     * <p>份数来自支付时固化的明细快照，退款不冲减，与销售额同口径。必须与金额查询分开，
     * 否则事件头与明细连接会让订单数和金额按明细行翻倍。</p>
     *
     * @param from      统计区间起点（含）
     * @param to        统计区间终点（不含）
     * @param windowIds 允许统计的档口集合；null 表示全平台
     * @return 每个档口的原始购买份数
     */
    @Select("""
            <script>
            SELECT e.window_id AS windowId,
                   COALESCE(SUM(i.quantity), 0) AS paidQuantity
            FROM statistics_sales_events e
            JOIN statistics_sales_event_items i ON i.event_id = e.event_id
            WHERE e.paid_at &gt;= #{from}
              AND e.paid_at &lt; #{to}
            <if test="windowIds != null">
              AND e.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            GROUP BY e.window_id
            </script>
            """)
    List<WindowSalesAggregate> selectSalesQuantityByWindow(
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("windowIds") List<Long> windowIds
    );

    /**
     * 按时间粒度聚合区间内的已支付流水。
     *
     * <p>{@code pattern} 由服务层白名单指定（日期、ISO 周或自然月），不使用客户端原始输入，
     * 避免把动态格式拼进 SQL。金额口径与档口聚合完全一致：首次支付归属，退款不冲减。</p>
     *
     * @param from      统计区间起点（含）
     * @param to        统计区间终点（不含）
     * @param windowIds 允许统计的档口集合；null 表示全平台
     * @param pattern   MySQL DATE_FORMAT 格式，仅来自服务层白名单
     * @return 按时间升序排列的流水点
     */
    @Select("""
            <script>
            SELECT DATE_FORMAT(e.paid_at, #{pattern}) AS period,
                   COUNT(*) AS orderCount,
                   COALESCE(SUM(e.payable_amount), 0) AS grossAmount
            FROM statistics_sales_events e
            WHERE e.paid_at &gt;= #{from}
              AND e.paid_at &lt; #{to}
            <if test="windowIds != null">
              AND e.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            GROUP BY period
            ORDER BY period ASC
            </script>
            """)
    List<SalesTrendPointDO> selectSalesTrend(
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("windowIds") List<Long> windowIds,
            @Param("pattern") String pattern
    );
}
