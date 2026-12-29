package com.hbue.ordering.statistics.mapper;

import com.hbue.ordering.statistics.model.ChannelSalesAggregate;
import com.hbue.ordering.statistics.model.HourlySalesAggregate;
import com.hbue.ordering.statistics.model.PreAggMetaDO;
import com.hbue.ordering.statistics.model.PreAggReconcileRow;
import com.hbue.ordering.statistics.model.ProductSalesAggregate;
import com.hbue.ordering.statistics.model.ProductWindowKey;
import com.hbue.ordering.statistics.model.RefundSalesAggregate;
import com.hbue.ordering.statistics.model.SalesTrendPointDO;
import com.hbue.ordering.statistics.model.WindowSalesAggregate;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端报表预聚合的数据访问层。
 *
 * <p>本 Mapper 同时承担两类职责，二者都只访问 {@code statistics_db}：</p>
 * <ol>
 *   <li><b>物化写入</b>：按 DAY / MONTH 周期从事实表重算预聚合行。写入前由调用方先按周期
 *       删除旧行，再在同一事务内执行 upsert，因此重复物化同一天/同一月结果一致；
 *       所有业务值都通过 {@code #{...}} 绑定，周期类型与周期键由服务层生成，不接受客户端原文。</li>
 *   <li><b>查询与对账</b>：按周期键范围读取预聚合行，供报表服务在区间被物化覆盖时替代实时明细扫描；
 *       对账查询分别从事实表与预聚合表按日汇总，交由任务在内存比对差异。</li>
 * </ol>
 *
 * <p>口径说明：支付按首次支付时间归属周期、退款按退款完成时间归属周期，退款不冲减销售额与份数；
 * 渠道空值统一归入 {@code UNKNOWN}；菜品行金额只累计非空 {@code line_amount}，
 * 缺失明细条数单独累计用于 {@code amountComplete} 判断。所有查询的 {@code windowIds}
 * 为 null 表示全平台不限档口，非 null 时由服务层按操作者范围生成，绝不接受客户端直接传入。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Mapper
public interface StatisticsPreAggregationMapper {

    // ==================== 元数据 ====================

    /**
     * 读取固定单行物化元数据。
     *
     * @return 元数据行；表尚未初始化时返回 null
     */
    @Select("""
            SELECT meta_id AS metaId,
                   first_materialized_date AS firstMaterializedDate,
                   last_materialized_date AS lastMaterializedDate,
                   version,
                   last_reconciled_at AS lastReconciledAt,
                   last_diff_count AS diffCount
            FROM statistics_preagg_meta
            WHERE meta_id = 1
            """)
    PreAggMetaDO selectMeta();

    /**
     * 推进已物化的自然日范围并递增版本。
     *
     * <p>起始日期只在原值为空或新值更早时前移，结束日期只在原值为空或新值更晚时后移，
     * 因此重复调用或乱序调用不会让范围回退；版本每次调用都 +1，用于让报表缓存失效。</p>
     *
     * @param first 本次物化的最早自然日（含）
     * @param last  本次物化的最晚自然日（含）
     * @return 受影响行数，正常为 1；元数据行缺失时为 0
     */
    @Update("""
            UPDATE statistics_preagg_meta
            SET first_materialized_date = CASE
                    WHEN first_materialized_date IS NULL OR #{first} < first_materialized_date THEN #{first}
                    ELSE first_materialized_date END,
                last_materialized_date = CASE
                    WHEN last_materialized_date IS NULL OR #{last} > last_materialized_date THEN #{last}
                    ELSE last_materialized_date END,
                version = version + 1
            WHERE meta_id = 1
            """)
    int advanceMeta(@Param("first") LocalDate first, @Param("last") LocalDate last);

    /**
     * 仅递增预聚合版本，用于近端重建或对账修复后让报表缓存失效。
     *
     * @return 受影响行数，正常为 1
     */
    @Update("UPDATE statistics_preagg_meta SET version = version + 1 WHERE meta_id = 1")
    int bumpVersion();

    /**
     * 记录最近一次对账时间与差异项数。
     *
     * @param reconciledAt 对账完成时间
     * @param diffCount    差异项数
     * @return 受影响行数，正常为 1
     */
    @Update("""
            UPDATE statistics_preagg_meta
            SET last_reconciled_at = #{reconciledAt}, last_diff_count = #{diffCount}
            WHERE meta_id = 1
            """)
    int updateReconcileResult(@Param("reconciledAt") LocalDateTime reconciledAt,
                              @Param("diffCount") int diffCount);

    /**
     * 查询事实表中最早的已结束业务日期，用于历史回填起点。
     *
     * <p>取支付事件与退款事件两者最早日期的较小值；两者都没有数据时返回 null，
     * 由调用方决定跳过本轮而不是伪造起始日期。</p>
     *
     * @return 最早事实日期；无事实时为 null
     */
    @Select("""
            SELECT MIN(d)
            FROM (SELECT MIN(DATE(paid_at)) AS d FROM statistics_sales_events
                  UNION ALL
                  SELECT MIN(DATE(refunded_at)) AS d FROM statistics_refund_events) AS t
            """)
    LocalDate selectEarliestFactDate();

    // ==================== 物化：删除旧周期行 ====================

    /**
     * 删除指定周期的支付与退款预聚合行。
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param periodKey  周期键
     * @return 删除行数
     */
    @Delete("DELETE FROM statistics_preagg_sales WHERE period_type = #{periodType} AND period_key = #{periodKey}")
    int deleteSales(@Param("periodType") String periodType, @Param("periodKey") String periodKey);

    /**
     * 删除指定周期的时段预聚合行。
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param periodKey  周期键
     * @return 删除行数
     */
    @Delete("DELETE FROM statistics_preagg_hourly WHERE period_type = #{periodType} AND period_key = #{periodKey}")
    int deleteHourly(@Param("periodType") String periodType, @Param("periodKey") String periodKey);

    /**
     * 删除指定周期的菜品预聚合行。
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param periodKey  周期键
     * @return 删除行数
     */
    @Delete("DELETE FROM statistics_preagg_product WHERE period_type = #{periodType} AND period_key = #{periodKey}")
    int deleteProduct(@Param("periodType") String periodType, @Param("periodKey") String periodKey);

    /**
     * 删除指定周期的渠道预聚合行。
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param periodKey  周期键
     * @return 删除行数
     */
    @Delete("DELETE FROM statistics_preagg_channel WHERE period_type = #{periodType} AND period_key = #{periodKey}")
    int deleteChannel(@Param("periodType") String periodType, @Param("periodKey") String periodKey);

    // ==================== 物化：支付与退款 ====================

    /**
     * 重算指定周期的支付订单数与应付金额，按档口分组。
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param periodKey  周期键
     * @param from       周期起点（含）
     * @param to         周期终点（不含）
     * @return 写入行数
     */
    @Insert("""
            INSERT INTO statistics_preagg_sales (period_type, period_key, window_id, order_count, gross_amount)
            SELECT #{periodType}, #{periodKey}, e.window_id, COUNT(*), COALESCE(SUM(e.payable_amount), 0)
            FROM statistics_sales_events e
            WHERE e.paid_at >= #{from}
              AND e.paid_at < #{to}
            GROUP BY e.window_id
            ON DUPLICATE KEY UPDATE order_count = VALUES(order_count), gross_amount = VALUES(gross_amount)
            """)
    int insertSalesPay(@Param("periodType") String periodType, @Param("periodKey") String periodKey,
                       @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /**
     * 重算指定周期的原始购买份数，按档口分组并合并到已有支付行。
     *
     * <p>份数来自支付时固化的明细快照，必须与订单金额分开统计，避免事件头与明细连接后
     * 金额与订单数按明细行翻倍。</p>
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param periodKey  周期键
     * @param from       周期起点（含）
     * @param to         周期终点（不含）
     * @return 写入行数
     */
    @Insert("""
            INSERT INTO statistics_preagg_sales (period_type, period_key, window_id, paid_quantity)
            SELECT #{periodType}, #{periodKey}, e.window_id, COALESCE(SUM(i.quantity), 0)
            FROM statistics_sales_events e
            JOIN statistics_sales_event_items i ON i.event_id = e.event_id
            WHERE e.paid_at >= #{from}
              AND e.paid_at < #{to}
            GROUP BY e.window_id
            ON DUPLICATE KEY UPDATE paid_quantity = VALUES(paid_quantity)
            """)
    int upsertSalesQuantity(@Param("periodType") String periodType, @Param("periodKey") String periodKey,
                            @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /**
     * 重算指定周期的退款金额与退款订单数，按档口分组并合并到已有行。
     *
     * <p>退款按 {@code refunded_at} 归属周期，不依赖同期是否有支付流水：只有退款的档口也会
     * 生成预聚合行，否则跨期退款在报表中会丢失。{@code refund_order_count} 只在本周期内
     * 按订单去重，跨周期区间不能直接累加。</p>
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param periodKey  周期键
     * @param from       周期起点（含）
     * @param to         周期终点（不含）
     * @return 写入行数
     */
    @Insert("""
            INSERT INTO statistics_preagg_sales (period_type, period_key, window_id, refund_amount, refund_order_count)
            SELECT #{periodType}, #{periodKey}, r.window_id, COALESCE(SUM(r.amount), 0), COUNT(DISTINCT r.order_id)
            FROM statistics_refund_events r
            WHERE r.refunded_at >= #{from}
              AND r.refunded_at < #{to}
            GROUP BY r.window_id
            ON DUPLICATE KEY UPDATE refund_amount = VALUES(refund_amount),
                                    refund_order_count = VALUES(refund_order_count)
            """)
    int upsertSalesRefund(@Param("periodType") String periodType, @Param("periodKey") String periodKey,
                          @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    // ==================== 物化：时段 ====================

    /**
     * 重算指定周期各小时的订单数与应付金额，按档口与小时分组。
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param periodKey  周期键
     * @param from       周期起点（含）
     * @param to         周期终点（不含）
     * @return 写入行数
     */
    @Insert("""
            INSERT INTO statistics_preagg_hourly
                (period_type, period_key, window_id, stat_hour, order_count, gross_amount)
            SELECT #{periodType}, #{periodKey}, e.window_id, HOUR(e.paid_at), COUNT(*),
                   COALESCE(SUM(e.payable_amount), 0)
            FROM statistics_sales_events e
            WHERE e.paid_at >= #{from}
              AND e.paid_at < #{to}
            GROUP BY e.window_id, HOUR(e.paid_at)
            ON DUPLICATE KEY UPDATE order_count = VALUES(order_count), gross_amount = VALUES(gross_amount)
            """)
    int insertHourlyMoney(@Param("periodType") String periodType, @Param("periodKey") String periodKey,
                          @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /**
     * 重算指定周期各小时的原始购买份数并合并到已有小时行。
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param periodKey  周期键
     * @param from       周期起点（含）
     * @param to         周期终点（不含）
     * @return 写入行数
     */
    @Insert("""
            INSERT INTO statistics_preagg_hourly
                (period_type, period_key, window_id, stat_hour, paid_quantity)
            SELECT #{periodType}, #{periodKey}, e.window_id, HOUR(e.paid_at), COALESCE(SUM(i.quantity), 0)
            FROM statistics_sales_events e
            JOIN statistics_sales_event_items i ON i.event_id = e.event_id
            WHERE e.paid_at >= #{from}
              AND e.paid_at < #{to}
            GROUP BY e.window_id, HOUR(e.paid_at)
            ON DUPLICATE KEY UPDATE paid_quantity = VALUES(paid_quantity)
            """)
    int upsertHourlyQuantity(@Param("periodType") String periodType, @Param("periodKey") String periodKey,
                             @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    // ==================== 物化：菜品 ====================

    /**
     * 重算指定周期菜品维度的份数、行金额、缺失条数与最新菜名。
     *
     * <p>最新菜名按 {@code paid_at DESC, item_id DESC} 取周期内最后一条明细，与实时排行
     * 名称口径一致；跨周期合并名称时由查询侧按 {@code latest_paid_at, latest_item_id} 再排序。</p>
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param periodKey  周期键
     * @param from       周期起点（含）
     * @param to         周期终点（不含）
     * @return 写入行数
     */
    @Insert("""
            INSERT INTO statistics_preagg_product
                (period_type, period_key, window_id, product_id, paid_quantity, gross_amount,
                 missing_amount_items, product_name, latest_item_id, latest_paid_at)
            SELECT #{periodType}, #{periodKey}, g.window_id, g.product_id, g.paid_quantity, g.gross_amount,
                   g.missing_amount_items, latest.product_name, latest.item_id, latest.paid_at
            FROM (
              SELECT e.window_id AS window_id,
                     i.product_id AS product_id,
                     COALESCE(SUM(i.quantity), 0) AS paid_quantity,
                     COALESCE(SUM(i.line_amount), 0) AS gross_amount,
                     SUM(CASE WHEN i.line_amount IS NULL THEN 1 ELSE 0 END) AS missing_amount_items
              FROM statistics_sales_events e
              JOIN statistics_sales_event_items i ON i.event_id = e.event_id
              WHERE e.paid_at >= #{from}
                AND e.paid_at < #{to}
              GROUP BY e.window_id, i.product_id
            ) g
            JOIN (
              SELECT e.window_id AS window_id,
                     i.product_id AS product_id,
                     i.product_name AS product_name,
                     i.item_id AS item_id,
                     e.paid_at AS paid_at,
                     ROW_NUMBER() OVER (
                       PARTITION BY e.window_id, i.product_id
                       ORDER BY e.paid_at DESC, i.item_id DESC
                     ) AS rn
              FROM statistics_sales_events e
              JOIN statistics_sales_event_items i ON i.event_id = e.event_id
              WHERE e.paid_at >= #{from}
                AND e.paid_at < #{to}
            ) latest ON latest.window_id = g.window_id
                    AND latest.product_id = g.product_id
                    AND latest.rn = 1
            ON DUPLICATE KEY UPDATE paid_quantity = VALUES(paid_quantity),
                                    gross_amount = VALUES(gross_amount),
                                    missing_amount_items = VALUES(missing_amount_items),
                                    product_name = VALUES(product_name),
                                    latest_item_id = VALUES(latest_item_id),
                                    latest_paid_at = VALUES(latest_paid_at)
            """)
    int insertProduct(@Param("periodType") String periodType, @Param("periodKey") String periodKey,
                      @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    // ==================== 物化：渠道 ====================

    /**
     * 重算指定周期各支付渠道的订单数与应付金额。
     *
     * <p>无渠道或渠道为空白的记录统一归入 {@code UNKNOWN}，不丢弃也不猜测渠道；
     * 归并表达式必须与实时查询、渠道份数查询保持完全一致。</p>
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param periodKey  周期键
     * @param from       周期起点（含）
     * @param to         周期终点（不含）
     * @return 写入行数
     */
    @Insert("""
            INSERT INTO statistics_preagg_channel
                (period_type, period_key, window_id, channel_code, order_count, gross_amount)
            SELECT #{periodType}, #{periodKey}, e.window_id,
                   CASE WHEN e.channel_code IS NULL OR TRIM(e.channel_code) = '' THEN 'UNKNOWN'
                        ELSE TRIM(e.channel_code) END AS channel_code,
                   COUNT(*), COALESCE(SUM(e.payable_amount), 0)
            FROM statistics_sales_events e
            WHERE e.paid_at >= #{from}
              AND e.paid_at < #{to}
            GROUP BY e.window_id, channel_code
            ON DUPLICATE KEY UPDATE order_count = VALUES(order_count), gross_amount = VALUES(gross_amount)
            """)
    int insertChannelMoney(@Param("periodType") String periodType, @Param("periodKey") String periodKey,
                           @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /**
     * 重算指定周期各支付渠道的原始购买份数并合并到已有渠道行。
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param periodKey  周期键
     * @param from       周期起点（含）
     * @param to         周期终点（不含）
     * @return 写入行数
     */
    @Insert("""
            INSERT INTO statistics_preagg_channel
                (period_type, period_key, window_id, channel_code, paid_quantity)
            SELECT #{periodType}, #{periodKey}, e.window_id,
                   CASE WHEN e.channel_code IS NULL OR TRIM(e.channel_code) = '' THEN 'UNKNOWN'
                        ELSE TRIM(e.channel_code) END AS channel_code,
                   COALESCE(SUM(i.quantity), 0)
            FROM statistics_sales_events e
            JOIN statistics_sales_event_items i ON i.event_id = e.event_id
            WHERE e.paid_at >= #{from}
              AND e.paid_at < #{to}
            GROUP BY e.window_id, channel_code
            ON DUPLICATE KEY UPDATE paid_quantity = VALUES(paid_quantity)
            """)
    int upsertChannelQuantity(@Param("periodType") String periodType, @Param("periodKey") String periodKey,
                              @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    // ==================== 查询：经营报表 ====================

    /**
     * 按档口聚合预聚合区间内的已支付订单数与应付金额。
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param fromKey    起始周期键（含）
     * @param toKey      结束周期键（不含）
     * @param windowIds  允许统计的档口集合；null 表示全平台
     * @return 每个档口的订单数与金额
     */
    @Select("""
            <script>
            SELECT s.window_id AS windowId,
                   COALESCE(SUM(s.order_count), 0) AS orderCount,
                   COALESCE(SUM(s.gross_amount), 0) AS grossAmount
            FROM statistics_preagg_sales s
            WHERE s.period_type = #{periodType}
              AND s.period_key &gt;= #{fromKey}
              AND s.period_key &lt; #{toKey}
            <if test="windowIds != null">
              AND s.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            GROUP BY s.window_id
            ORDER BY grossAmount DESC, s.window_id ASC
            </script>
            """)
    List<WindowSalesAggregate> selectSalesByWindow(@Param("periodType") String periodType,
                                                   @Param("fromKey") String fromKey,
                                                   @Param("toKey") String toKey,
                                                   @Param("windowIds") List<Long> windowIds);

    /**
     * 按档口聚合预聚合区间内的原始购买份数。
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param fromKey    起始周期键（含）
     * @param toKey      结束周期键（不含）
     * @param windowIds  允许统计的档口集合；null 表示全平台
     * @return 每个档口的份数
     */
    @Select("""
            <script>
            SELECT s.window_id AS windowId,
                   COALESCE(SUM(s.paid_quantity), 0) AS paidQuantity
            FROM statistics_preagg_sales s
            WHERE s.period_type = #{periodType}
              AND s.period_key &gt;= #{fromKey}
              AND s.period_key &lt; #{toKey}
            <if test="windowIds != null">
              AND s.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            GROUP BY s.window_id
            </script>
            """)
    List<WindowSalesAggregate> selectQuantityByWindow(@Param("periodType") String periodType,
                                                      @Param("fromKey") String fromKey,
                                                      @Param("toKey") String toKey,
                                                      @Param("windowIds") List<Long> windowIds);

    /**
     * 按档口聚合预聚合区间内的退款金额与退款订单数。
     *
     * <p>返回的 {@code refundOrderCount} 是各周期去重订单数的合计，只在单一周期内精确；
     * 跨周期报表的区间退款订单数由报表服务用退款事实表重新计算，不直接使用本列合计。</p>
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param fromKey    起始周期键（含）
     * @param toKey      结束周期键（不含）
     * @param windowIds  允许统计的档口集合；null 表示全平台
     * @return 每个档口的退款金额与退款订单数
     */
    @Select("""
            <script>
            SELECT s.window_id AS windowId,
                   COALESCE(SUM(s.refund_amount), 0) AS refundAmount,
                   COALESCE(SUM(s.refund_order_count), 0) AS refundOrderCount
            FROM statistics_preagg_sales s
            WHERE s.period_type = #{periodType}
              AND s.period_key &gt;= #{fromKey}
              AND s.period_key &lt; #{toKey}
            <if test="windowIds != null">
              AND s.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            GROUP BY s.window_id
            </script>
            """)
    List<RefundSalesAggregate> selectRefundByWindow(@Param("periodType") String periodType,
                                                    @Param("fromKey") String fromKey,
                                                    @Param("toKey") String toKey,
                                                    @Param("windowIds") List<Long> windowIds);

    /**
     * 按时间粒度聚合日预聚合行的已支付流水。
     *
     * <p>趋势统一从 DAY 行聚合（即使区间按月对齐），保证日/周/月/年各粒度趋势点都精确；
     * {@code pattern} 只来自服务层白名单，绝不拼接客户端原文。</p>
     *
     * @param fromKey   起始自然日键（含，YYYY-MM-DD）
     * @param toKey     结束自然日键（不含，YYYY-MM-DD）
     * @param windowIds 允许统计的档口集合；null 表示全平台
     * @param pattern   MySQL DATE_FORMAT 格式，仅来自服务层白名单
     * @return 按时间升序排列的流水点
     */
    @Select("""
            <script>
            SELECT DATE_FORMAT(STR_TO_DATE(s.period_key, '%Y-%m-%d'), #{pattern}) AS period,
                   COALESCE(SUM(s.order_count), 0) AS orderCount,
                   COALESCE(SUM(s.gross_amount), 0) AS grossAmount
            FROM statistics_preagg_sales s
            WHERE s.period_type = 'DAY'
              AND s.period_key &gt;= #{fromKey}
              AND s.period_key &lt; #{toKey}
            <if test="windowIds != null">
              AND s.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            GROUP BY period
            ORDER BY period ASC
            </script>
            """)
    List<SalesTrendPointDO> selectDailySalesTrend(@Param("fromKey") String fromKey,
                                                  @Param("toKey") String toKey,
                                                  @Param("windowIds") List<Long> windowIds,
                                                  @Param("pattern") String pattern);

    /**
     * 按时间粒度聚合日预聚合行的原始购买份数。
     *
     * @param fromKey   起始自然日键（含，YYYY-MM-DD）
     * @param toKey     结束自然日键（不含，YYYY-MM-DD）
     * @param windowIds 允许统计的档口集合；null 表示全平台
     * @param pattern   MySQL DATE_FORMAT 格式，仅来自服务层白名单
     * @return 每个时间粒度的份数
     */
    @Select("""
            <script>
            SELECT DATE_FORMAT(STR_TO_DATE(s.period_key, '%Y-%m-%d'), #{pattern}) AS period,
                   COALESCE(SUM(s.paid_quantity), 0) AS paidQuantity
            FROM statistics_preagg_sales s
            WHERE s.period_type = 'DAY'
              AND s.period_key &gt;= #{fromKey}
              AND s.period_key &lt; #{toKey}
            <if test="windowIds != null">
              AND s.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            GROUP BY period
            ORDER BY period ASC
            </script>
            """)
    List<SalesTrendPointDO> selectDailyQuantityTrend(@Param("fromKey") String fromKey,
                                                     @Param("toKey") String toKey,
                                                     @Param("windowIds") List<Long> windowIds,
                                                     @Param("pattern") String pattern);

    /**
     * 按小时聚合日预聚合行的已支付流水，用于 HOUR 粒度趋势。
     *
     * <p>小时标签拼接为 {@code YYYY-MM-DD HH}，与实时查询的 {@code DATE_FORMAT(paid_at,'%Y-%m-%d %H')}
     * 输出格式完全一致。</p>
     *
     * @param fromKey   起始自然日键（含，YYYY-MM-DD）
     * @param toKey     结束自然日键（不含，YYYY-MM-DD）
     * @param windowIds 允许统计的档口集合；null 表示全平台
     * @return 按小时升序排列的流水点
     */
    @Select("""
            <script>
            SELECT CONCAT(h.period_key, ' ', LPAD(h.stat_hour, 2, '0')) AS period,
                   COALESCE(SUM(h.order_count), 0) AS orderCount,
                   COALESCE(SUM(h.gross_amount), 0) AS grossAmount
            FROM statistics_preagg_hourly h
            WHERE h.period_type = 'DAY'
              AND h.period_key &gt;= #{fromKey}
              AND h.period_key &lt; #{toKey}
            <if test="windowIds != null">
              AND h.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            GROUP BY h.period_key, h.stat_hour
            ORDER BY period ASC
            </script>
            """)
    List<SalesTrendPointDO> selectHourlySalesTrend(@Param("fromKey") String fromKey,
                                                   @Param("toKey") String toKey,
                                                   @Param("windowIds") List<Long> windowIds);

    /**
     * 按小时聚合日预聚合行的原始购买份数，用于 HOUR 粒度趋势。
     *
     * @param fromKey   起始自然日键（含，YYYY-MM-DD）
     * @param toKey     结束自然日键（不含，YYYY-MM-DD）
     * @param windowIds 允许统计的档口集合；null 表示全平台
     * @return 按小时升序排列的份数点
     */
    @Select("""
            <script>
            SELECT CONCAT(h.period_key, ' ', LPAD(h.stat_hour, 2, '0')) AS period,
                   COALESCE(SUM(h.paid_quantity), 0) AS paidQuantity
            FROM statistics_preagg_hourly h
            WHERE h.period_type = 'DAY'
              AND h.period_key &gt;= #{fromKey}
              AND h.period_key &lt; #{toKey}
            <if test="windowIds != null">
              AND h.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            GROUP BY h.period_key, h.stat_hour
            ORDER BY period ASC
            </script>
            """)
    List<SalesTrendPointDO> selectHourlyQuantityTrend(@Param("fromKey") String fromKey,
                                                      @Param("toKey") String toKey,
                                                      @Param("windowIds") List<Long> windowIds);

    // ==================== 查询：时段与渠道 ====================

    /**
     * 按小时聚合预聚合区间内的订单数与应付金额。
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param fromKey    起始周期键（含）
     * @param toKey      结束周期键（不含）
     * @param windowIds  允许统计的档口集合；null 表示全平台
     * @return 每小时订单数与金额
     */
    @Select("""
            <script>
            SELECT h.stat_hour AS hour,
                   COALESCE(SUM(h.order_count), 0) AS orderCount,
                   COALESCE(SUM(h.gross_amount), 0) AS grossAmount
            FROM statistics_preagg_hourly h
            WHERE h.period_type = #{periodType}
              AND h.period_key &gt;= #{fromKey}
              AND h.period_key &lt; #{toKey}
            <if test="windowIds != null">
              AND h.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            GROUP BY h.stat_hour
            ORDER BY hour ASC
            </script>
            """)
    List<HourlySalesAggregate> selectSalesByHour(@Param("periodType") String periodType,
                                                 @Param("fromKey") String fromKey,
                                                 @Param("toKey") String toKey,
                                                 @Param("windowIds") List<Long> windowIds);

    /**
     * 按小时聚合预聚合区间内的原始购买份数。
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param fromKey    起始周期键（含）
     * @param toKey      结束周期键（不含）
     * @param windowIds  允许统计的档口集合；null 表示全平台
     * @return 每小时份数
     */
    @Select("""
            <script>
            SELECT h.stat_hour AS hour,
                   COALESCE(SUM(h.paid_quantity), 0) AS paidQuantity
            FROM statistics_preagg_hourly h
            WHERE h.period_type = #{periodType}
              AND h.period_key &gt;= #{fromKey}
              AND h.period_key &lt; #{toKey}
            <if test="windowIds != null">
              AND h.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            GROUP BY h.stat_hour
            ORDER BY hour ASC
            </script>
            """)
    List<HourlySalesAggregate> selectQuantityByHour(@Param("periodType") String periodType,
                                                    @Param("fromKey") String fromKey,
                                                    @Param("toKey") String toKey,
                                                    @Param("windowIds") List<Long> windowIds);

    /**
     * 按支付渠道聚合预聚合区间内的订单数与应付金额。
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param fromKey    起始周期键（含）
     * @param toKey      结束周期键（不含）
     * @param windowIds  允许统计的档口集合；null 表示全平台
     * @return 每个渠道的订单数与金额
     */
    @Select("""
            <script>
            SELECT c.channel_code AS channelCode,
                   COALESCE(SUM(c.order_count), 0) AS orderCount,
                   COALESCE(SUM(c.gross_amount), 0) AS grossAmount
            FROM statistics_preagg_channel c
            WHERE c.period_type = #{periodType}
              AND c.period_key &gt;= #{fromKey}
              AND c.period_key &lt; #{toKey}
            <if test="windowIds != null">
              AND c.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            GROUP BY c.channel_code
            ORDER BY grossAmount DESC, channelCode ASC
            </script>
            """)
    List<ChannelSalesAggregate> selectChannelSales(@Param("periodType") String periodType,
                                                  @Param("fromKey") String fromKey,
                                                  @Param("toKey") String toKey,
                                                  @Param("windowIds") List<Long> windowIds);

    /**
     * 按支付渠道聚合预聚合区间内的原始购买份数。
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param fromKey    起始周期键（含）
     * @param toKey      结束周期键（不含）
     * @param windowIds  允许统计的档口集合；null 表示全平台
     * @return 每个渠道的份数
     */
    @Select("""
            <script>
            SELECT c.channel_code AS channelCode,
                   COALESCE(SUM(c.paid_quantity), 0) AS paidQuantity
            FROM statistics_preagg_channel c
            WHERE c.period_type = #{periodType}
              AND c.period_key &gt;= #{fromKey}
              AND c.period_key &lt; #{toKey}
            <if test="windowIds != null">
              AND c.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            GROUP BY c.channel_code
            </script>
            """)
    List<ChannelSalesAggregate> selectChannelQuantity(@Param("periodType") String periodType,
                                                      @Param("fromKey") String fromKey,
                                                      @Param("toKey") String toKey,
                                                      @Param("windowIds") List<Long> windowIds);

    // ==================== 查询：菜品排行 ====================

    /**
     * 按档口与菜品聚合预聚合区间内的份数与行金额。
     *
     * <p>排序由服务层白名单决定：{@code sortByAmount} 为 true 时按行金额合计降序、份数降序、
     * 菜品主键升序、档口主键升序；否则按份数降序、菜品主键升序、档口主键升序。
     * {@code limit} 由服务层校验为 1-100 后作为绑定参数传入。</p>
     *
     * @param periodType   周期类型 DAY / MONTH
     * @param fromKey      起始周期键（含）
     * @param toKey        结束周期键（不含）
     * @param windowIds    允许统计的档口集合；null 表示全平台
     * @param limit        返回条数上限
     * @param sortByAmount 是否按行金额合计排序
     * @return 按请求口径排序的菜品档口聚合
     */
    @Select("""
            <script>
            SELECT p.window_id AS windowId,
                   p.product_id AS productId,
                   COALESCE(SUM(p.paid_quantity), 0) AS paidQuantity,
                   COALESCE(SUM(p.gross_amount), 0) AS grossAmount
            FROM statistics_preagg_product p
            WHERE p.period_type = #{periodType}
              AND p.period_key &gt;= #{fromKey}
              AND p.period_key &lt; #{toKey}
            <if test="windowIds != null">
              AND p.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            GROUP BY p.window_id, p.product_id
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
    List<ProductSalesAggregate> selectProductRanking(@Param("periodType") String periodType,
                                                     @Param("fromKey") String fromKey,
                                                     @Param("toKey") String toKey,
                                                     @Param("windowIds") List<Long> windowIds,
                                                     @Param("limit") int limit,
                                                     @Param("sortByAmount") boolean sortByAmount);

    /**
     * 汇总预聚合区间内缺少行金额的明细条数。
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param fromKey    起始周期键（含）
     * @param toKey      结束周期键（不含）
     * @param windowIds  允许统计的档口集合；null 表示全平台
     * @return 缺少行金额的明细条数合计
     */
    @Select("""
            <script>
            SELECT COALESCE(SUM(p.missing_amount_items), 0)
            FROM statistics_preagg_product p
            WHERE p.period_type = #{periodType}
              AND p.period_key &gt;= #{fromKey}
              AND p.period_key &lt; #{toKey}
            <if test="windowIds != null">
              AND p.window_id IN
              <foreach collection="windowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
            </if>
            </script>
            """)
    Long selectMissingLineAmount(@Param("periodType") String periodType,
                                 @Param("fromKey") String fromKey,
                                 @Param("toKey") String toKey,
                                 @Param("windowIds") List<Long> windowIds);

    /**
     * 查询指定档口与菜品组合在预聚合区间内最近一笔支付的菜名快照。
     *
     * <p>固定读取 DAY 行并按 {@code latest_paid_at DESC, latest_item_id DESC} 取每组第一条，
     * 与实时查询按支付时间与明细主键倒序取最新名称的口径一致。调用方必须保证
     * {@code pairs} 非空，避免生成非法的空 IN 条件。</p>
     *
     * @param fromKey 起始自然日键（含，YYYY-MM-DD）
     * @param toKey   结束自然日键（不含，YYYY-MM-DD）
     * @param pairs   排行已选出的档口与菜品组合，非空
     * @return 每个组合的最新菜名快照
     */
    @Select("""
            <script>
            SELECT t.windowId AS windowId,
                   t.productId AS productId,
                   t.productName AS productName
            FROM (
              SELECT p.window_id AS windowId,
                     p.product_id AS productId,
                     p.product_name AS productName,
                     ROW_NUMBER() OVER (
                       PARTITION BY p.window_id, p.product_id
                       ORDER BY p.latest_paid_at DESC, p.latest_item_id DESC
                     ) AS rn
              FROM statistics_preagg_product p
              WHERE p.period_type = 'DAY'
                AND p.period_key &gt;= #{fromKey}
                AND p.period_key &lt; #{toKey}
                AND (p.window_id, p.product_id) IN
                <foreach collection="pairs" item="pair" open="(" separator="," close=")">
                  (#{pair.windowId}, #{pair.productId})
                </foreach>
            ) t
            WHERE t.rn = 1
            </script>
            """)
    List<ProductSalesAggregate> selectLatestProductNames(@Param("fromKey") String fromKey,
                                                         @Param("toKey") String toKey,
                                                         @Param("pairs") List<ProductWindowKey> pairs);

    // ==================== 对账：事实侧按日汇总 ====================

    /**
     * 事实侧按支付自然日汇总已支付订单数与应付金额。
     *
     * @param from 区间起点（含）
     * @param to   区间终点（不含）
     * @return 每天一行（只包含有事实的日期）
     */
    @Select("""
            SELECT DATE_FORMAT(e.paid_at, '%Y-%m-%d') AS dayKey,
                   COUNT(*) AS orderCount,
                   COALESCE(SUM(e.payable_amount), 0) AS grossAmount
            FROM statistics_sales_events e
            WHERE e.paid_at >= #{from}
              AND e.paid_at < #{to}
            GROUP BY dayKey
            ORDER BY dayKey ASC
            """)
    List<PreAggReconcileRow> selectFactPayByDay(@Param("from") LocalDateTime from,
                                                @Param("to") LocalDateTime to);

    /**
     * 事实侧按支付自然日汇总原始购买份数与缺少行金额的明细条数。
     *
     * @param from 区间起点（含）
     * @param to   区间终点（不含）
     * @return 每天一行（只包含有事实的日期）
     */
    @Select("""
            SELECT DATE_FORMAT(e.paid_at, '%Y-%m-%d') AS dayKey,
                   COALESCE(SUM(i.quantity), 0) AS paidQuantity,
                   SUM(CASE WHEN i.line_amount IS NULL THEN 1 ELSE 0 END) AS missingAmountItems
            FROM statistics_sales_events e
            JOIN statistics_sales_event_items i ON i.event_id = e.event_id
            WHERE e.paid_at >= #{from}
              AND e.paid_at < #{to}
            GROUP BY dayKey
            ORDER BY dayKey ASC
            """)
    List<PreAggReconcileRow> selectFactQuantityByDay(@Param("from") LocalDateTime from,
                                                     @Param("to") LocalDateTime to);

    /**
     * 事实侧按退款完成自然日汇总退款金额。
     *
     * @param from 区间起点（含）
     * @param to   区间终点（不含）
     * @return 每天一行（只包含有退款的日期）
     */
    @Select("""
            SELECT DATE_FORMAT(r.refunded_at, '%Y-%m-%d') AS dayKey,
                   COALESCE(SUM(r.amount), 0) AS refundAmount
            FROM statistics_refund_events r
            WHERE r.refunded_at >= #{from}
              AND r.refunded_at < #{to}
            GROUP BY dayKey
            ORDER BY dayKey ASC
            """)
    List<PreAggReconcileRow> selectFactRefundByDay(@Param("from") LocalDateTime from,
                                                   @Param("to") LocalDateTime to);

    // ==================== 对账：预聚合侧按日汇总 ====================

    /**
     * 预聚合销售表按自然日汇总，作为对账基准。
     *
     * @param fromKey 起始自然日键（含）
     * @param toKey   结束自然日键（不含）
     * @return 每天一行
     */
    @Select("""
            SELECT s.period_key AS dayKey,
                   COALESCE(SUM(s.order_count), 0) AS orderCount,
                   COALESCE(SUM(s.gross_amount), 0) AS grossAmount,
                   COALESCE(SUM(s.paid_quantity), 0) AS paidQuantity,
                   COALESCE(SUM(s.refund_amount), 0) AS refundAmount
            FROM statistics_preagg_sales s
            WHERE s.period_type = 'DAY'
              AND s.period_key >= #{fromKey}
              AND s.period_key < #{toKey}
            GROUP BY s.period_key
            ORDER BY s.period_key ASC
            """)
    List<PreAggReconcileRow> selectPreAggSalesByDay(@Param("fromKey") String fromKey,
                                                    @Param("toKey") String toKey);

    /**
     * 预聚合时段表按自然日汇总订单数、金额与份数。
     *
     * @param fromKey 起始自然日键（含）
     * @param toKey   结束自然日键（不含）
     * @return 每天一行
     */
    @Select("""
            SELECT h.period_key AS dayKey,
                   COALESCE(SUM(h.order_count), 0) AS orderCount,
                   COALESCE(SUM(h.gross_amount), 0) AS grossAmount,
                   COALESCE(SUM(h.paid_quantity), 0) AS paidQuantity
            FROM statistics_preagg_hourly h
            WHERE h.period_type = 'DAY'
              AND h.period_key >= #{fromKey}
              AND h.period_key < #{toKey}
            GROUP BY h.period_key
            ORDER BY h.period_key ASC
            """)
    List<PreAggReconcileRow> selectPreAggHourlyByDay(@Param("fromKey") String fromKey,
                                                     @Param("toKey") String toKey);

    /**
     * 预聚合菜品表按自然日汇总份数、行金额与缺失条数。
     *
     * @param fromKey 起始自然日键（含）
     * @param toKey   结束自然日键（不含）
     * @return 每天一行
     */
    @Select("""
            SELECT p.period_key AS dayKey,
                   COALESCE(SUM(p.paid_quantity), 0) AS paidQuantity,
                   COALESCE(SUM(p.gross_amount), 0) AS grossAmount,
                   COALESCE(SUM(p.missing_amount_items), 0) AS missingAmountItems
            FROM statistics_preagg_product p
            WHERE p.period_type = 'DAY'
              AND p.period_key >= #{fromKey}
              AND p.period_key < #{toKey}
            GROUP BY p.period_key
            ORDER BY p.period_key ASC
            """)
    List<PreAggReconcileRow> selectPreAggProductByDay(@Param("fromKey") String fromKey,
                                                      @Param("toKey") String toKey);

    /**
     * 预聚合渠道表按自然日汇总订单数、金额与份数。
     *
     * @param fromKey 起始自然日键（含）
     * @param toKey   结束自然日键（不含）
     * @return 每天一行
     */
    @Select("""
            SELECT c.period_key AS dayKey,
                   COALESCE(SUM(c.order_count), 0) AS orderCount,
                   COALESCE(SUM(c.gross_amount), 0) AS grossAmount,
                   COALESCE(SUM(c.paid_quantity), 0) AS paidQuantity
            FROM statistics_preagg_channel c
            WHERE c.period_type = 'DAY'
              AND c.period_key >= #{fromKey}
              AND c.period_key < #{toKey}
            GROUP BY c.period_key
            ORDER BY c.period_key ASC
            """)
    List<PreAggReconcileRow> selectPreAggChannelByDay(@Param("fromKey") String fromKey,
                                                      @Param("toKey") String toKey);
}
