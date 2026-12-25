package com.hbue.ordering.ai.mapper;

import com.hbue.ordering.ai.model.AiUserMemoryDO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 长期偏好记忆台账 Mapper（MyBatis 原生注解 SQL）。
 *
 * <p>所有业务值一律使用 {@code #{...}} 绑定参数，不拼接字符串；列名显式 AS 为驼峰别名，
 * 不依赖全局下划线转驼峰配置。运行账号 {@code ai_service} 只需 SELECT/INSERT/UPDATE/DELETE
 * 权限，建表与授权由 V21 迁移脚本由管理员执行。</p>
 *
 * @author order-system
 * @date 2026-12-25
 */
@Mapper
public interface AiUserMemoryMapper {

    /** 查询列清单（显式别名，保证映射稳定）。 */
    String COLUMNS = "id, user_id AS userId, memory_type AS memoryType, content, source, confidence, "
            + "content_hash AS contentHash, collection_name AS collectionName, doc_id AS docId, "
            + "embedding_model AS embeddingModel, embedding_dimension AS embeddingDimension, status, "
            + "expires_at AS expiresAt, created_at AS createdAt, updated_at AS updatedAt";

    /**
     * 按主键与归属用户查询记忆条目。
     *
     * <p>删除单条时必须同时带 user_id 条件，防止越权删除他人记忆；查不到与不属于当前用户
     * 返回同样的 null，由服务层统一转换为「记忆不存在」。</p>
     *
     * @param id     记忆主键
     * @param userId 当前登录用户内部编号
     * @return 记忆行；不存在或不属于该用户时返回 null
     */
    @Select("SELECT " + COLUMNS + " FROM ai_user_memory WHERE id = #{id} AND user_id = #{userId} LIMIT 1")
    AiUserMemoryDO selectByIdAndUserId(@Param("id") long id, @Param("userId") long userId);

    /**
     * 按向量主键查询台账行（召回后回查状态与归属）。
     *
     * @param docId Milvus 向量主键
     * @return 台账行；不存在时返回 null
     */
    @Select("SELECT " + COLUMNS + " FROM ai_user_memory WHERE doc_id = #{docId} LIMIT 1")
    AiUserMemoryDO selectByDocId(@Param("docId") String docId);

    /**
     * 按用户与内容哈希查询已存在条目（去重与 PENDING 重试使用）。
     *
     * @param userId      用户内部编号
     * @param contentHash 正文 SHA-256
     * @return 已存在条目；不存在时返回 null
     */
    @Select("SELECT " + COLUMNS + " FROM ai_user_memory WHERE user_id = #{userId} AND content_hash = #{contentHash} LIMIT 1")
    AiUserMemoryDO selectByUserIdAndHash(@Param("userId") long userId, @Param("contentHash") String contentHash);

    /**
     * 查询指定用户的全部台账行（清空、注销清理使用，包含 PENDING/ACTIVE/DELETING）。
     *
     * @param userId 用户内部编号
     * @return 该用户全部记忆行，按主键升序
     */
    @Select("SELECT " + COLUMNS + " FROM ai_user_memory WHERE user_id = #{userId} ORDER BY id ASC")
    List<AiUserMemoryDO> selectByUserId(@Param("userId") long userId);

    /**
     * 查询指定用户当前可展示、可召回的有效记忆（ACTIVE 且未过期）。
     *
     * @param userId 用户内部编号
     * @param now    当前时间
     * @return 未过期有效记忆，最新写入的在前，最多 100 条
     */
    @Select("SELECT " + COLUMNS + " FROM ai_user_memory "
            + "WHERE user_id = #{userId} AND status = 'ACTIVE' AND expires_at > #{now} "
            + "ORDER BY created_at DESC, id DESC LIMIT 100")
    List<AiUserMemoryDO> selectActiveByUserId(@Param("userId") long userId, @Param("now") LocalDateTime now);

    /**
     * 插入待写向量台账行（状态 PENDING，doc_id 已预生成）。
     *
     * <p>同一用户相同内容由唯一键 {@code uk_ai_user_memory_user_hash} 兜底，并发重复写入时
     * 抛出唯一键冲突异常，由服务层回读并按幂等或冲突处理。</p>
     *
     * @param row 待插入台账行
     * @return 影响行数
     */
    @Insert("""
            INSERT INTO ai_user_memory
            (user_id, memory_type, content, source, confidence, content_hash,
             collection_name, doc_id, embedding_model, embedding_dimension, status, expires_at)
            VALUES
            (#{userId}, #{memoryType}, #{content}, #{source}, #{confidence}, #{contentHash},
             #{collectionName}, #{docId}, #{embeddingModel}, #{embeddingDimension}, #{status}, #{expiresAt})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(AiUserMemoryDO row);

    /**
     * 向量写入成功后把台账更新为 ACTIVE，并记录实际使用的模型与维度。
     *
     * <p>只更新仍处于 PENDING 的行，避免与并发删除/注销标记互相覆盖：若返回 0 说明期间
     * 状态已被改变（例如用户已清空），调用方应补偿删除刚写入的向量。</p>
     *
     * @param id                 台账主键
     * @param embeddingModel     embedding 模型名
     * @param embeddingDimension 向量维度
     * @return 更新行数
     */
    @Update("UPDATE ai_user_memory SET status = 'ACTIVE', embedding_model = #{embeddingModel}, "
            + "embedding_dimension = #{embeddingDimension} WHERE id = #{id} AND status = 'PENDING'")
    int markActive(@Param("id") long id,
                   @Param("embeddingModel") String embeddingModel,
                   @Param("embeddingDimension") int embeddingDimension);

    /**
     * 把指定用户的全部记忆标记为 DELETING（账号注销清理入口）。
     *
     * <p>先落删除意图再删向量与台账：后续任一步骤失败时，行仍留在台账且状态为 DELETING，
     * 定时重试任务据此重新执行清理并记录告警日志。</p>
     *
     * @param userId 用户内部编号
     * @return 标记行数
     */
    @Update("UPDATE ai_user_memory SET status = 'DELETING' WHERE user_id = #{userId} AND status <> 'DELETING'")
    int markDeletingByUserId(@Param("userId") long userId);

    /**
     * 删除单条记忆（同时校验归属用户）。
     *
     * @param id     记忆主键
     * @param userId 当前登录用户内部编号
     * @return 删除行数
     */
    @Delete("DELETE FROM ai_user_memory WHERE id = #{id} AND user_id = #{userId}")
    int deleteByIdAndUserId(@Param("id") long id, @Param("userId") long userId);

    /**
     * 删除指定用户的全部记忆台账行。
     *
     * @param userId 用户内部编号
     * @return 删除行数
     */
    @Delete("DELETE FROM ai_user_memory WHERE user_id = #{userId}")
    int deleteByUserId(@Param("userId") long userId);

    /**
     * 查询一批已过期记忆（含 PENDING/ACTIVE/DELETING），供清理任务先删向量再删台账。
     *
     * @param now   当前时间
     * @param limit 单批上限
     * @return 已过期记忆行，按过期时间升序
     */
    @Select("SELECT " + COLUMNS + " FROM ai_user_memory WHERE expires_at <= #{now} "
            + "ORDER BY expires_at ASC, id ASC LIMIT #{limit}")
    List<AiUserMemoryDO> selectExpiredBatch(@Param("now") LocalDateTime now, @Param("limit") int limit);

    /**
     * 按主键批量删除台账行（过期清理使用）。
     *
     * @param ids 台账主键列表，调用方保证非空且数量受限
     * @return 删除行数
     */
    @Delete("<script>DELETE FROM ai_user_memory WHERE id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach></script>")
    int deleteByIds(@Param("ids") List<Long> ids);

    /**
     * 查询仍有 DELETING 残留的用户编号，供删除重试任务逐用户重试。
     *
     * @param limit 单批用户数上限
     * @return 去重后的用户内部编号列表
     */
    @Select("SELECT DISTINCT user_id FROM ai_user_memory WHERE status = 'DELETING' ORDER BY user_id ASC LIMIT #{limit}")
    List<Long> selectDistinctDeletingUserIds(@Param("limit") int limit);
}
