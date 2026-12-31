package com.hbue.ordering.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.user.model.ContentReportDO;
import com.hbue.ordering.user.model.ReportAggregateDO;
import com.hbue.ordering.user.model.ReportSummaryDO;
import com.hbue.ordering.user.model.ReportTargetSnapshot;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 内容举报队列数据访问接口（表 content_report）。
 *
 * <p>写入走 MyBatis-Plus 的 insert；这里只放去重判断、累计计数、聚合查询与按对象改状态。
 * 聚合在数据库完成，列表排序直接按次数倒序，不在应用内存里拼装全量明细。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Mapper
public interface ContentReportMapper extends BaseMapper<ContentReportDO> {

    /**
     * 同一举报人是否已举报过该对象。
     *
     * @param reporterId 举报人 ID
     * @param targetType 对象类型
     * @param targetId   对象公开标识
     * @return 命中条数
     */
    @Select("SELECT COUNT(*) FROM content_report WHERE reporter_id = #{reporterId} "
            + "AND target_type = #{targetType} AND target_id = #{targetId}")
    long countByReporterAndTarget(@Param("reporterId") Long reporterId,
                                  @Param("targetType") String targetType,
                                  @Param("targetId") String targetId);

    /**
     * 统计某对象的累计举报次数，用于消息里的"当前累计"文案。
     *
     * @param targetType 对象类型
     * @param targetId   对象公开标识
     * @return 累计次数
     */
    @Select("SELECT COUNT(*) FROM content_report WHERE target_type = #{targetType} AND target_id = #{targetId}")
    long countByTarget(@Param("targetType") String targetType, @Param("targetId") String targetId);

    /**
     * 举报队列：按对象聚合，次数多的排前面；同次数按最近举报时间倒序。
     *
     * <p>状态优先级用 CASE 映射成数字，保证「同一对象还有一条待受理」时不会被已处置的记录盖住。
     * 类型集合用 GROUP_CONCAT 去重，便于列表直接展示"人身攻击、垃圾灌水"。</p>
     *
     * <p>经理类受理方（总经理、食堂经理）只受理评论类举报，且必须落在其数据范围内，
     * 因此这里接受受理方的类型限制与范围限制：类型限制用 {@code scopeTargetType}，
     * 范围限制用 {@code scopeRestricted} 加餐厅/档口编号集合。系统管理员不传限制，
     * 看到全部类型与全部数据。</p>
     *
     * @param status             状态过滤，可空
     * @param targetType         对象类型过滤（受理方自选），可空
     * @param scopeTargetType    受理方可处理的类型限制，可空表示不限
     * @param scopeRestricted     是否按数据范围收敛
     * @param scopeRestaurantIds 可见的餐厅编号集合，可空
     * @param scopeWindowIds     可见的档口编号集合，可空
     * @return 聚合后的队列行
     */
    @Select("""
            <script>
            SELECT target_type AS targetType,
                   target_id AS targetId,
                   MAX(target_content) AS targetContent,
                   MAX(target_user_uuid) AS targetUserUuid,
                   MAX(target_user_name) AS targetUserName,
                   COUNT(DISTINCT reporter_id) AS reporterCount,
                   GROUP_CONCAT(DISTINCT report_type ORDER BY report_type SEPARATOR ',') AS reportTypes,
                   COUNT(*) AS reportCount,
                   MAX(created_at) AS lastReportedAt,
                   MIN(CASE status
                       WHEN 'PENDING' THEN 0
                       WHEN 'PROCESSING' THEN 1
                       WHEN 'RESOLVED' THEN 2
                       ELSE 3
                   END) AS statusRank
            FROM content_report
            WHERE 1 = 1
            <if test="status != null and status != ''">
                AND status = #{status}
            </if>
            <if test="targetType != null and targetType != ''">
                AND target_type = #{targetType}
            </if>
            <if test="scopeTargetType != null and scopeTargetType != ''">
                AND target_type = #{scopeTargetType}
            </if>
            <if test="scopeRestricted">
                AND (
                <if test="scopeRestaurantIds != null">
                    source_restaurant_id IN
                    <foreach collection="scopeRestaurantIds" item="restaurantId" open="(" separator="," close=")">#{restaurantId}</foreach>
                </if>
                <if test="scopeRestaurantIds != null and scopeWindowIds != null">
                    OR
                </if>
                <if test="scopeWindowIds != null">
                    source_window_id IN
                    <foreach collection="scopeWindowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
                </if>
                )
            </if>
            GROUP BY target_type, target_id
            ORDER BY reportCount DESC, lastReportedAt DESC
            </script>
            """)
    List<ReportAggregateDO> selectAggregates(@Param("status") String status,
                                             @Param("targetType") String targetType,
                                             @Param("scopeTargetType") String scopeTargetType,
                                             @Param("scopeRestricted") boolean scopeRestricted,
                                             @Param("scopeRestaurantIds") List<Long> scopeRestaurantIds,
                                             @Param("scopeWindowIds") List<Long> scopeWindowIds);

    /**
     * 按对象整体更新状态；处置不需要逐条改明细。
     *
     * @param targetType 对象类型
     * @param targetId   对象公开标识
     * @param status     目标状态
     * @param operatorId 操作管理员 ID
     * @return 受影响行数
     */
    @Update("UPDATE content_report SET status = #{status}, operator_id = #{operatorId}, updated_at = NOW() "
            + "WHERE target_type = #{targetType} AND target_id = #{targetId}")
    int updateStatusByTarget(@Param("targetType") String targetType,
                             @Param("targetId") String targetId,
                             @Param("status") String status,
                             @Param("operatorId") Long operatorId);

    /**
     * 队列概览：按「对象」而不是「举报条数」计数。
     *
     * <p>管理员要处理的是对象数：同一个对象被 5 个人举报仍只处理一次。
     * 因此待受理与处理中都用 {@code COUNT(DISTINCT 类型:标识)}；今日处置同理，
     * 只有 {@code totalReports} 是明细条数，用于说明"共收到多少条举报"。</p>
     *
     * <p>概览与队列列表必须同一口径：经理类受理方只统计自己可见的评论类举报，
     * 否则页头角标会大于列表行数，出现「角标 12 但只有 5 行」。</p>
     *
     * @param scopeTargetType    受理方可处理的类型限制，可空表示不限
     * @param scopeRestricted     是否按数据范围收敛
     * @param scopeRestaurantIds 可见的餐厅编号集合，可空
     * @param scopeWindowIds     可见的档口编号集合，可空
     * @return 概览计数；表为空时各项为 0
     */
    @Select("""
            <script>
            SELECT
                COUNT(DISTINCT CASE WHEN status = 'PENDING'
                    THEN CONCAT(target_type, ':', target_id) END) AS pending,
                COUNT(DISTINCT CASE WHEN status = 'PROCESSING'
                    THEN CONCAT(target_type, ':', target_id) END) AS processing,
                COUNT(DISTINCT CASE WHEN status = 'RESOLVED' AND updated_at >= CURRENT_DATE
                    THEN CONCAT(target_type, ':', target_id) END) AS resolvedToday,
                COUNT(*) AS totalReports
            FROM content_report
            WHERE 1 = 1
            <if test="scopeTargetType != null and scopeTargetType != ''">
                AND target_type = #{scopeTargetType}
            </if>
            <if test="scopeRestricted">
                AND (
                <if test="scopeRestaurantIds != null">
                    source_restaurant_id IN
                    <foreach collection="scopeRestaurantIds" item="restaurantId" open="(" separator="," close=")">#{restaurantId}</foreach>
                </if>
                <if test="scopeRestaurantIds != null and scopeWindowIds != null">
                    OR
                </if>
                <if test="scopeWindowIds != null">
                    source_window_id IN
                    <foreach collection="scopeWindowIds" item="windowId" open="(" separator="," close=")">#{windowId}</foreach>
                </if>
                )
            </if>
            </script>
            """)
    ReportSummaryDO selectSummary(@Param("scopeTargetType") String scopeTargetType,
                                   @Param("scopeRestricted") boolean scopeRestricted,
                                   @Param("scopeRestaurantIds") List<Long> scopeRestaurantIds,
                                   @Param("scopeWindowIds") List<Long> scopeWindowIds);

    /**
     * 读取某个被举报对象的最新一条举报快照。
     *
     * <p>受理处置前用它确认三件事：最新举报编号（生成处置来源）、被举报作者
     * （头像、昵称处置需要）、来源档口与餐厅（数据范围校验需要）。</p>
     *
     * @param targetType 对象类型
     * @param targetId   对象公开标识
     * @return 最新快照；该对象没有任何举报时返回 null
     */
    @Select("SELECT id AS reportId, target_user_uuid AS targetUserUuid, "
            + "source_window_id AS sourceWindowId, source_restaurant_id AS sourceRestaurantId "
            + "FROM content_report WHERE target_type = #{targetType} AND target_id = #{targetId} "
            + "ORDER BY id DESC LIMIT 1")
    ReportTargetSnapshot selectLatestTarget(@Param("targetType") String targetType,
                                            @Param("targetId") String targetId);
}
