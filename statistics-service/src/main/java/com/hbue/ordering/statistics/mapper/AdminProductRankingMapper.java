package com.hbue.ordering.statistics.mapper;

import com.hbue.ordering.statistics.model.ProductSalesAggregate;
import com.hbue.ordering.statistics.model.ProductWindowKey;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端菜品销量排行的数据访问层。
 *
 * <p>只读取统计服务自有的已支付事实表：份数来自 {@code statistics_sales_event_items.quantity}，
 * 时间与档口来自 {@code statistics_sales_events.paid_at/window_id}。不连接订单库或商品库；
 * {@code windowIds} 为 null 表示全平台不限档口，非 null 时由服务层按操作者范围生成，
 * 绝不接受客户端直接传入。</p>
 *
 * @author order-system
 * @date 2026-12-29
 */
@Mapper
public interface AdminProductRankingMapper {

    /**
     * 按档口与菜品聚合区间内的已支付原始购买份数与明细行金额。
     *
     * <p>排序由服务层白名单决定：{@code sortByAmount} 为 true 时按行金额合计降序、份数降序、
     * 菜品主键升序、档口主键升序；否则按份数降序、菜品主键升序、档口主键升序。两种排序都
     * 包含完整次序键，保证同值结果稳定。{@code limit} 由服务层校验为 1-100 后作为绑定参数传入，
     * 不拼接 SQL。行金额缺失的历史明细不计入 {@code SUM(line_amount)}，完整性由
     * {@link #countMissingLineAmount} 单独判定。</p>
     *
     * @param from         统计区间起点（含）
     * @param to           统计区间终点（不含）
     * @param windowIds    允许统计的档口集合；null 表示全平台
     * @param limit        返回条数上限
     * @param sortByAmount 是否按行金额合计排序
     * @return 按请求口径排序的菜品档口聚合
     */
    @Select("""
            <script>
            SELECT e.window_id AS windowId,
                   i.product_id AS productId,
                   COALESCE(SUM(i.quantity), 0) AS paidQuantity,
                   COALESCE(SUM(i.line_amount), 0) AS grossAmount
            FROM statistics_sales_events e
            JOIN statistics_sales_event_items i ON i.event_id = e.event_id
            WHERE e.paid_at &gt;= #{from}
              AND e.paid_at &lt; #{to}
            <if test="windowIds != null">
              AND e.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            GROUP BY e.window_id, i.product_id
            <choose>
              <when test="sortByAmount">
                ORDER BY grossAmount DESC, paidQuantity DESC, productId ASC, windowId ASC
              </when>
              <otherwise>
                ORDER BY paidQuantity DESC, productId ASC, windowId ASC
              </otherwise>
            </choose>
            LIMIT #{limit}
            </script>
            """)
    List<ProductSalesAggregate> selectProductRanking(
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("windowIds") List<Long> windowIds,
            @Param("limit") int limit,
            @Param("sortByAmount") boolean sortByAmount
    );

    /**
     * 统计区间内缺少明细行金额的已支付明细条数。
     *
     * <p>用于判定排行响应的 {@code amountComplete}：大于 0 说明历史事件尚未回填行金额，
     * 按销售额排序的结果只是「已具备金额部分」的合计，前端必须提示数据不完整，
     * 不能把缺失当 0 当作完整销售额。</p>
     *
     * @param from      统计区间起点（含）
     * @param to        统计区间终点（不含）
     * @param windowIds 允许统计的档口集合；null 表示全平台
     * @return 缺少行金额的明细条数
     */
    @Select("""
            <script>
            SELECT COUNT(*)
            FROM statistics_sales_events e
            JOIN statistics_sales_event_items i ON i.event_id = e.event_id
            WHERE e.paid_at &gt;= #{from}
              AND e.paid_at &lt; #{to}
              AND i.line_amount IS NULL
            <if test="windowIds != null">
              AND e.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            </script>
            """)
    Long countMissingLineAmount(
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("windowIds") List<Long> windowIds
    );

    /**
     * 查询指定档口与菜品组合在区间内最近一笔支付明细的菜名快照。
     *
     * <p>同一菜品可能改名，排行只展示区间内最新名称。先用窗口函数按
     * {@code (window_id, product_id)} 分组、按支付时间与明细主键倒序取第一条，
     * 再限定在排行已选出的组合集合内，避免为补菜名扫描整个区间的全部明细。
     * 调用方必须保证 {@code pairs} 非空，否则不会生成非法的空 IN 条件。</p>
     *
     * @param from  统计区间起点（含）
     * @param to    统计区间终点（不含）
     * @param pairs 排行已选出的档口与菜品组合，非空
     * @return 每个组合的最新菜名快照
     */
    @Select("""
            <script>
            SELECT t.windowId AS windowId,
                   t.productId AS productId,
                   t.productName AS productName
            FROM (
              SELECT e.window_id AS windowId,
                     i.product_id AS productId,
                     i.product_name AS productName,
                     ROW_NUMBER() OVER (
                       PARTITION BY e.window_id, i.product_id
                       ORDER BY e.paid_at DESC, i.item_id DESC
                     ) AS rn
              FROM statistics_sales_events e
              JOIN statistics_sales_event_items i ON i.event_id = e.event_id
              WHERE e.paid_at &gt;= #{from}
                AND e.paid_at &lt; #{to}
                AND (e.window_id, i.product_id) IN
                <foreach collection="pairs" item="pair" open="(" separator="," close=")">
                  (#{pair.windowId}, #{pair.productId})
                </foreach>
            ) t
            WHERE t.rn = 1
            </script>
            """)
    List<ProductSalesAggregate> selectLatestProductNames(
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("pairs") List<ProductWindowKey> pairs
    );
}
