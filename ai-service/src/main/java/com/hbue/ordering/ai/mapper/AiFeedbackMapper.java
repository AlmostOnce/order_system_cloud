package com.hbue.ordering.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.ai.model.AiFeedbackDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * AI 用户反馈数据访问。
 *
 * <p>单条查询与写入使用注解 SQL；时间窗聚合统计因可选场景条件使用 XML 动态标签
 * {@code <script>}。所有业务值一律通过 {@code #{...}} 参数绑定，禁止拼接字符串。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@Mapper
public interface AiFeedbackMapper extends BaseMapper<AiFeedbackDO> {

    /**
     * 按调用主键与用户编号查询已有反馈，用于幂等重复提交判断。
     *
     * @param invocationId 模型调用主键
     * @param userId       当前用户内部编号
     * @return 已存在的反馈行；未反馈时返回 null
     */
    @Select("""
            SELECT id, invocation_id, user_id, rating, reason, created_at
            FROM ai_feedback
            WHERE invocation_id = #{invocationId}
              AND user_id = #{userId}
            LIMIT 1
            """)
    AiFeedbackDO selectByInvocationAndUser(@Param("invocationId") long invocationId,
                                           @Param("userId") long userId);

    /**
     * 新增一条用户反馈并回填自增主键。
     *
     * @param row 待插入的反馈记录
     * @return 影响行数，正常为 1
     */
    @Insert("""
            INSERT INTO ai_feedback (invocation_id, user_id, rating, reason)
            VALUES (#{invocationId}, #{userId}, #{rating}, #{reason})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertFeedback(AiFeedbackDO row);

    /**
     * 更新已有反馈的评价与原因，保持同用户同调用的唯一记录语义。
     *
     * @param id     反馈主键
     * @param rating 新评价（1 或 -1）
     * @param reason 新原因，可为空
     * @return 影响行数
     */
    @Update("""
            UPDATE ai_feedback
            SET rating = #{rating}, reason = #{reason}
            WHERE id = #{id}
            """)
    int updateFeedback(@Param("id") long id,
                       @Param("rating") int rating,
                       @Param("reason") String reason);

    /**
     * 按时间窗聚合反馈数量与正负分布。
     *
     * <p>左关联 {@code ai_invocation_log} 获取场景、提供方与模型维度；若对应审计行
     * 已归档清理，仍保留计数并归入 {@code unknown}，避免统计口径悄悄漏算负面评价。</p>
     *
     * @param fromTime  起始时间（含）
     * @param toTime    结束时间（含）
     * @param sceneCode 可选场景编码筛选；为空表示汇总全部场景
     * @return 按场景、提供方、模型分组的统计行
     */
    @Select("""
            <script>
            SELECT COALESCE(l.scene_code, 'unknown') AS scene_code,
                   COALESCE(l.provider, 'unknown') AS provider,
                   COALESCE(l.model, 'unknown') AS model,
                   COUNT(f.id) AS total_count,
                   SUM(CASE WHEN f.rating = 1 THEN 1 ELSE 0 END) AS positive_count,
                   SUM(CASE WHEN f.rating = -1 THEN 1 ELSE 0 END) AS negative_count
            FROM ai_feedback f
            LEFT JOIN ai_invocation_log l ON l.id = f.invocation_id
            WHERE f.created_at &gt;= #{fromTime}
              AND f.created_at &lt;= #{toTime}
              <if test="sceneCode != null and sceneCode != ''">
                  AND l.scene_code = #{sceneCode}
              </if>
            GROUP BY COALESCE(l.scene_code, 'unknown'),
                     COALESCE(l.provider, 'unknown'),
                     COALESCE(l.model, 'unknown')
            ORDER BY negative_count DESC, total_count DESC
            </script>
            """)
    List<SummaryRow> selectSummary(@Param("fromTime") LocalDateTime fromTime,
                                   @Param("toTime") LocalDateTime toTime,
                                   @Param("sceneCode") String sceneCode);

    /**
     * 统计指定时间窗内最常见的负面反馈原因。
     *
     * <p>仅统计踩（{@code rating = -1}）且填写了非空原因的记录，便于运营优先定位
     * 高频问题。</p>
     *
     * @param fromTime  起始时间（含）
     * @param toTime    结束时间（含）
     * @param sceneCode 可选场景编码筛选
     * @param limit     返回条数上限
     * @return 原因及出现次数，按次数降序
     */
    @Select("""
            <script>
            SELECT f.reason AS reason,
                   COUNT(f.id) AS count
            FROM ai_feedback f
            LEFT JOIN ai_invocation_log l ON l.id = f.invocation_id
            WHERE f.created_at &gt;= #{fromTime}
              AND f.created_at &lt;= #{toTime}
              AND f.rating = -1
              AND f.reason IS NOT NULL
              AND TRIM(f.reason) != ''
              <if test="sceneCode != null and sceneCode != ''">
                  AND l.scene_code = #{sceneCode}
              </if>
            GROUP BY f.reason
            ORDER BY count DESC
            LIMIT #{limit}
            </script>
            """)
    List<ReasonRow> selectTopNegativeReasons(@Param("fromTime") LocalDateTime fromTime,
                                             @Param("toTime") LocalDateTime toTime,
                                             @Param("sceneCode") String sceneCode,
                                             @Param("limit") int limit);

    /**
     * 汇总查询结果映射。
     *
     * @param sceneCode     场景编码
     * @param provider      模型提供方
     * @param model         模型名
     * @param totalCount    总反馈数
     * @param positiveCount 赞数
     * @param negativeCount 踩数
     */
    record SummaryRow(String sceneCode, String provider, String model,
                      long totalCount, long positiveCount, long negativeCount) {
    }

    /**
     * 负面原因分布查询结果映射。
     *
     * @param reason 原因文本
     * @param count  出现次数
     */
    record ReasonRow(String reason, long count) {
    }
}
