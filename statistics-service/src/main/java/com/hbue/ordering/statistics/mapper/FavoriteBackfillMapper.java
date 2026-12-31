package com.hbue.ordering.statistics.mapper;

import com.hbue.ordering.statistics.model.FavoriteBackfillMetaDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 收藏榜历史回填进度元数据的数据访问层。
 *
 * <p>固定单行 meta_id=1，通过幂等初始化与单调更新支持服务重启后断点续跑；
 * 所有更新只前进不回退，避免并发或重试把已完成进度覆盖回初始状态。</p>
 */
@Mapper
public interface FavoriteBackfillMapper {

    /**
     * 幂等初始化固定单行元数据；已存在时保留既有进度。
     *
     * @return 插入行数，重复执行返回 0
     */
    @Insert("INSERT IGNORE INTO statistics_favorite_backfill_meta (meta_id) VALUES (1)")
    int insertMetaIfAbsent();

    /**
     * 读取回填进度；正常情况下始终存在 meta_id=1 一行。
     *
     * @return 回填进度元数据；未初始化时返回 null
     */
    @Select("""
            SELECT meta_id AS metaId, last_event_id AS lastEventId,
                   snapshot_completed AS snapshotCompleted, backfill_completed_at AS backfillCompletedAt
            FROM statistics_favorite_backfill_meta
            WHERE meta_id = 1
            """)
    FavoriteBackfillMetaDO selectMeta();

    /**
     * 推进已回放的发件箱事件编号上界，只允许前进。
     *
     * @param lastEventId 本页末条事件编号
     * @return 受影响行数
     */
    @Update("""
            UPDATE statistics_favorite_backfill_meta
            SET last_event_id = GREATEST(last_event_id, #{lastEventId})
            WHERE meta_id = 1
            """)
    int updateLastEventId(long lastEventId);

    /**
     * 标记当前有效收藏快照已补齐老收藏；重复执行保持幂等。
     *
     * @return 受影响行数
     */
    @Update("UPDATE statistics_favorite_backfill_meta SET snapshot_completed = 1 WHERE meta_id = 1")
    int markSnapshotCompleted();

    /**
     * 标记首次全量回填完成；已有完成时间时不覆盖。
     *
     * @return 受影响行数
     */
    @Update("""
            UPDATE statistics_favorite_backfill_meta
            SET backfill_completed_at = COALESCE(backfill_completed_at, CURRENT_TIMESTAMP)
            WHERE meta_id = 1
            """)
    int markBackfillCompleted();
}
