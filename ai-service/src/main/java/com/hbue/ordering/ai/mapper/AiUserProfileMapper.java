package com.hbue.ordering.ai.mapper;

import com.hbue.ordering.ai.model.AiUserProfileDO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;

/**
 * 用户画像快照 Mapper（MyBatis 原生注解 SQL）。
 *
 * <p>所有业务值一律使用 {@code #{...}} 绑定参数，不拼接字符串。列名显式 AS 为驼峰别名，
 * 不依赖全局下划线转驼峰配置。运行账号 {@code ai_service} 只需 SELECT/INSERT/UPDATE/DELETE
 * 权限；建表与授权由 V20 迁移脚本由管理员执行。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Mapper
public interface AiUserProfileMapper {

    /** 查询列清单（显式别名，保证映射稳定）。 */
    String COLUMNS = "id, user_id AS userId, favorite_window_ids AS favoriteWindowIds, "
            + "taste_tags AS tasteTags, price_band AS priceBand, avoid_tags AS avoidTags, "
            + "profile_summary AS profileSummary, version, source_window_at AS sourceWindowAt, "
            + "expires_at AS expiresAt, created_at AS createdAt, updated_at AS updatedAt";

    /**
     * 按用户内部编号读取画像快照。
     *
     * @param userId 用户内部编号
     * @return 画像行；不存在时返回 null
     */
    @Select("SELECT " + COLUMNS + " FROM ai_user_profile WHERE user_id = #{userId} LIMIT 1")
    AiUserProfileDO selectByUserId(@Param("userId") long userId);

    /**
     * 插入或按唯一键覆盖用户画像快照；覆盖时版本号加 1，sent/expiry 同步刷新。
     * 并发重算同一用户时由数据库行锁串行化，不会写入重复用户行。
     *
     * @param row 已组装并校验长度的画像实体
     */
    @Insert("""
            INSERT INTO ai_user_profile
            (user_id, favorite_window_ids, taste_tags, price_band, avoid_tags, profile_summary,
             version, source_window_at, expires_at)
            VALUES
            (#{userId}, #{favoriteWindowIds}, #{tasteTags}, #{priceBand}, #{avoidTags}, #{profileSummary},
             1, #{sourceWindowAt}, #{expiresAt})
            ON DUPLICATE KEY UPDATE
                favorite_window_ids = VALUES(favorite_window_ids),
                taste_tags = VALUES(taste_tags),
                price_band = VALUES(price_band),
                avoid_tags = VALUES(avoid_tags),
                profile_summary = VALUES(profile_summary),
                version = version + 1,
                source_window_at = VALUES(source_window_at),
                expires_at = VALUES(expires_at)
            """)
    void upsert(AiUserProfileDO row);

    /**
     * 删除指定用户画像（注销清理或主动删除画像调用）。
     *
     * @param userId 用户内部编号
     * @return 删除行数
     */
    @Delete("DELETE FROM ai_user_profile WHERE user_id = #{userId}")
    int deleteByUserId(@Param("userId") long userId);

    /**
     * 单批删除已过期画像，带 LIMIT 防止大事务长锁；调度任务循环调用直至不足一批。
     *
     * @param now     当前时间
     * @param batchSize 单批删除上限（代码侧限定 50~1000）
     * @return 本批实际删除行数
     */
    @Delete("DELETE FROM ai_user_profile WHERE expires_at IS NOT NULL AND expires_at < #{now} LIMIT #{batchSize}")
    int deleteExpiredBatch(@Param("now") LocalDateTime now, @Param("batchSize") int batchSize);
}
