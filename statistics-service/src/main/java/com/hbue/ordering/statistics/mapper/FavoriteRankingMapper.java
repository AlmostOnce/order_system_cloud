package com.hbue.ordering.statistics.mapper;

import com.hbue.ordering.statistics.model.FavoriteEventDO;
import com.hbue.ordering.statistics.model.FavoriteRankingRow;
import com.hbue.ordering.statistics.model.FavoriteStateDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 收藏榜事实表、当前状态表与聚合查询的数据访问层。
 *
 * <p>只访问 statistics_db 的收藏统计表，不连接 user_db；用户标识统一以 HMAC 哈希落库。
 * 状态表更新使用单条 SQL 内版本比较，依赖行锁原子完成，禁止在 Java 中先查后写，
 * 避免实时消费与历史回填并发覆盖。</p>
 */
@Mapper
public interface FavoriteRankingMapper {

    /**
     * 幂等写入收藏事件事实，首次写入返回 1，已存在（主键或版本唯一键冲突）返回 0。
     *
     * <p>事实表只追加不更新；返回 0 时由服务层回查比对载荷，一致则吸收、不一致则抛错交 MQ 重试。</p>
     *
     * @param event 待写入的收藏事件事实
     * @return 1 首次写入、0 已存在
     */
    @Insert("""
            INSERT IGNORE INTO statistics_favorite_events
                (event_id, source_version, product_id, user_hash, active, changed_at)
            VALUES (#{eventId}, #{sourceVersion}, #{productId}, #{userHash}, #{active}, #{changedAt})
            """)
    int insertEventIfAbsent(FavoriteEventDO event);

    /**
     * 按稳定事件键读取已存事实，用于重复消息的逐字段一致性校验。
     *
     * @param eventId 事件键 favorite:{id}
     * @return 已存事实；不存在时返回 null
     */
    @Select("""
            SELECT event_id AS eventId, source_version AS sourceVersion, product_id AS productId,
                   user_hash AS userHash, active, changed_at AS changedAt
            FROM statistics_favorite_events
            WHERE event_id = #{eventId}
            """)
    FavoriteEventDO selectEventByEventId(@Param("eventId") String eventId);

    /**
     * 按发件箱编号读取已存事实，用于识别 source_version 唯一键冲突（不同事件键复用同一版本）。
     *
     * @param sourceVersion 发件箱自增编号
     * @return 已存事实；不存在时返回 null
     */
    @Select("""
            SELECT event_id AS eventId, source_version AS sourceVersion, product_id AS productId,
                   user_hash AS userHash, active, changed_at AS changedAt
            FROM statistics_favorite_events
            WHERE source_version = #{sourceVersion}
            """)
    FavoriteEventDO selectEventBySourceVersion(@Param("sourceVersion") long sourceVersion);

    /**
     * 版本保护 upsert：仅当新事件版本严格大于既有版本时才覆盖 active 与 changed_at。
     *
     * <p>版本比较放在 SQL 内由行锁原子完成：旧版本迟到、重复消息或历史快照（source_version=0）
     * 都不会覆盖更新的状态；取消墓碑行保留在表中，持续压制旧收藏事件复活。</p>
     *
     * @param state 收藏当前状态
     * @return 受影响行数（重复或旧版本可能返回 0，不代表失败）
     */
    @Insert("""
            INSERT INTO statistics_favorite_states
                (product_id, user_hash, source_version, active, changed_at)
            VALUES (#{productId}, #{userHash}, #{sourceVersion}, #{active}, #{changedAt})
            ON DUPLICATE KEY UPDATE
                active = IF(VALUES(source_version) > source_version, VALUES(active), active),
                changed_at = IF(VALUES(source_version) > source_version, VALUES(changed_at), changed_at),
                source_version = GREATEST(source_version, VALUES(source_version))
            """)
    int upsertStateIfNewer(FavoriteStateDO state);

    /**
     * 收藏总榜聚合：当前仍有效收藏（active=1）按菜品计数，人数降序、菜品编号升序稳定排序。
     *
     * @param limit 返回条数上限，调用方已校验 1 至 100
     * @return 菜品及净收藏人数
     */
    @Select("""
            SELECT product_id AS productId, COUNT(*) AS favoriteCount
            FROM statistics_favorite_states
            WHERE active = 1
            GROUP BY product_id
            ORDER BY favoriteCount DESC, productId ASC
            LIMIT #{limit}
            """)
    List<FavoriteRankingRow> listAllRanking(@Param("limit") int limit);

    /**
     * 收藏月榜/周榜聚合：统计区间内新增收藏动作（active=1）按用户哈希去重计数。
     *
     * <p>区间为左闭右开 [start, end)，命中 (active, changed_at, product_id) 索引，只扫描当期数据；
     * 同一用户同周期内反复收藏由 COUNT(DISTINCT user_hash) 天然去重。</p>
     *
     * @param start 区间起点（含），按 UTC+8 本地时间解释
     * @param end   区间终点（不含）
     * @param limit 返回条数上限
     * @return 菜品及当期新增收藏去重人数
     */
    @Select("""
            SELECT product_id AS productId, COUNT(DISTINCT user_hash) AS favoriteCount
            FROM statistics_favorite_events
            WHERE active = 1 AND changed_at >= #{start} AND changed_at < #{end}
            GROUP BY product_id
            ORDER BY favoriteCount DESC, productId ASC
            LIMIT #{limit}
            """)
    List<FavoriteRankingRow> listPeriodRanking(@Param("start") LocalDateTime start,
                                               @Param("end") LocalDateTime end,
                                               @Param("limit") int limit);

    /**
     * 总榜最新数据更新时间：当前有效状态行的最近更新时间。
     *
     * @return 最近更新时间；空榜返回 null
     */
    @Select("SELECT MAX(updated_at) FROM statistics_favorite_states WHERE active = 1")
    LocalDateTime selectLatestStateUpdatedAt();

    /**
     * 月榜/周榜最新数据更新时间：统计区间内新增收藏事实的最近落库时间。
     *
     * @param start 区间起点（含）
     * @param end   区间终点（不含）
     * @return 最近落库时间；区间内无收藏事实时返回 null
     */
    @Select("""
            SELECT MAX(created_at) FROM statistics_favorite_events
            WHERE active = 1 AND changed_at >= #{start} AND changed_at < #{end}
            """)
    LocalDateTime selectLatestEventCreatedAt(@Param("start") LocalDateTime start,
                                             @Param("end") LocalDateTime end);
}
