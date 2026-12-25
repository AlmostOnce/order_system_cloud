package com.hbue.ordering.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.ai.model.AiMessageOutboxDO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * AI 展示消息投递数据访问。
 *
 * <p>三条 SQL 都用注解原生写法，所有业务值一律通过 {@code #{...}} 参数绑定，不做字符串
 * 拼接，避免正文或标识被当成 SQL 片段执行。</p>
 *
 * <p>扫描条件刻意包含 {@code attempts < maxAttempts}：达到最大尝试次数的记录留在表里
 * 但不再被捞出，等价于死信。不用额外的状态列，是为了让表结构保持与既有迁移脚本一致，
 * 排查时用 {@code attempts} 与 {@code delivered_at} 两个字段即可判断一条记录的状态。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Mapper
public interface AiMessageOutboxMapper extends BaseMapper<AiMessageOutboxDO> {

    /**
     * 插入一条投递任务。
     *
     * <p>attempts、next_attempt_at、created_at、updated_at 由数据库默认值写入，
     * 保证新建任务立即可被扫描到。</p>
     *
     * @param row 投递任务
     * @return 影响行数
     */
    @Insert("""
            INSERT INTO ai_message_outbox
                (event_uuid, conversation_id, user_id, user_message_uuid, message_uuid,
                 user_message, assistant_message, ai_scene, ai_model, input_tokens, output_tokens)
            VALUES
                (#{eventUuid}, #{conversationId}, #{userId}, #{userMessageUuid}, #{messageUuid},
                 #{userMessage}, #{assistantMessage}, #{aiScene}, #{aiModel}, #{inputTokens}, #{outputTokens})
            """)
    int insert(AiMessageOutboxDO row);

    /**
     * 扫描到期的待投递任务。
     *
     * <p>按主键升序返回：同一会话的多轮对话必须按生成顺序投递，否则回答可能先于
     * 提问落库，破坏会话内的消息顺序。</p>
     *
     * @param now          当前时间
     * @param maxAttempts  最大尝试次数，达到上限的记录不再捞出
     * @param limit        单批最大条数
     * @return 待投递任务列表
     */
    @Select("""
            SELECT id, event_uuid, conversation_id, user_id, user_message_uuid, message_uuid,
                   user_message, assistant_message, ai_scene, ai_model, input_tokens, output_tokens,
                   attempts, next_attempt_at, delivered_at, last_error, created_at, updated_at
            FROM ai_message_outbox
            WHERE delivered_at IS NULL
              AND next_attempt_at <= #{now}
              AND attempts < #{maxAttempts}
            ORDER BY id
            LIMIT #{limit}
            """)
    List<AiMessageOutboxDO> selectPending(@Param("now") LocalDateTime now,
                                           @Param("maxAttempts") int maxAttempts,
                                           @Param("limit") int limit);

    /**
     * 标记投递成功。
     *
     * <p>条件里限定 {@code delivered_at IS NULL}：并发或重复调用时第二次更新会影响
     * 0 行，调用方据此可以识别「已被别的实例投递」。</p>
     *
     * @param id          任务主键
     * @param deliveredAt 投递成功时间
     * @return 影响行数
     */
    @Update("""
            UPDATE ai_message_outbox
            SET delivered_at = #{deliveredAt}, attempts = attempts + 1, last_error = ''
            WHERE id = #{id} AND delivered_at IS NULL
            """)
    int markDelivered(@Param("id") long id, @Param("deliveredAt") LocalDateTime deliveredAt);

    /**
     * 标记本次投递失败并安排下次投递。
     *
     * <p>尝试次数由调用方显式给出而不是自增：永久性失败需要直接把次数写到达标上限，
     * 让这条记录立刻停止被扫描（等价于死信），而不是白白重试若干次。</p>
     *
     * @param id            任务主键
     * @param attempts      累计尝试次数
     * @param nextAttemptAt 下次投递时间
     * @param lastError     失败原因摘要，不含正文
     * @return 影响行数
     */
    @Update("""
            UPDATE ai_message_outbox
            SET attempts = #{attempts}, next_attempt_at = #{nextAttemptAt}, last_error = #{lastError}
            WHERE id = #{id} AND delivered_at IS NULL
            """)
    int markFailed(@Param("id") long id,
                   @Param("attempts") int attempts,
                   @Param("nextAttemptAt") LocalDateTime nextAttemptAt,
                   @Param("lastError") String lastError);

    /**
     * 查询某用户某场景最近一次会话标识。
     *
     * <p>助手历史按「用户 + 场景」分段：同一场景的连续提问复用同一 conversation_id，
     * 不同场景各自独立。取最新一条记录即可拿到可续聊的会话标识；没有记录时返回 null。</p>
     *
     * @param userId 用户内部编号
     * @param scene  AI 场景编码
     * @return 最近一次会话标识，无记录时为 null
     */
    @Select("""
            SELECT conversation_id
            FROM ai_message_outbox
            WHERE user_id = #{userId} AND ai_scene = #{scene}
            ORDER BY id DESC
            LIMIT 1
            """)
    String selectLatestConversationId(@Param("userId") long userId, @Param("scene") String scene);

    /**
     * 查询某会话最近若干轮展示记录，按主键倒序返回。
     *
     * <p>条件同时限定用户、场景与会话标识：即使会话标识被猜到，也只能读到本人本场景
     * 的记录。调用方取回后自行翻转为时间升序。</p>
     *
     * @param userId         用户内部编号
     * @param scene          AI 场景编码
     * @param conversationId 会话标识
     * @param limit          最多返回的轮数
     * @return 最近若干轮投递记录
     */
    @Select("""
            SELECT id, event_uuid, conversation_id, user_id, user_message_uuid, message_uuid,
                   user_message, assistant_message, ai_scene, ai_model, input_tokens, output_tokens,
                   attempts, next_attempt_at, delivered_at, last_error, created_at, updated_at
            FROM ai_message_outbox
            WHERE user_id = #{userId} AND ai_scene = #{scene} AND conversation_id = #{conversationId}
            ORDER BY id DESC
            LIMIT #{limit}
            """)
    List<AiMessageOutboxDO> selectRecentByConversation(@Param("userId") long userId,
                                                       @Param("scene") String scene,
                                                       @Param("conversationId") String conversationId,
                                                       @Param("limit") int limit);

    /**
     * 删除某用户的全部展示消息投递记录。
     *
     * <p>用户主动清空对话历史时调用：已投递与待投递记录都含对话正文，一并删除，
     * 避免待投递记录在清空后继续投递把消息写回通知侧。</p>
     *
     * @param userId 用户内部编号
     * @return 删除行数
     */
    @Delete("DELETE FROM ai_message_outbox WHERE user_id = #{userId}")
    int deleteByUserId(@Param("userId") long userId);

    /**
     * 删除创建时间早于留存截止时间的投递记录。
     *
     * <p>定时清理任务使用：已投递、死信与长期未投递的记录都按同一留存期清理，
     * 避免正文在投递账本中长期残留。</p>
     *
     * @param cutoff 留存截止时间
     * @return 删除行数
     */
    @Delete("DELETE FROM ai_message_outbox WHERE created_at < #{cutoff}")
    int deleteCreatedBefore(@Param("cutoff") LocalDateTime cutoff);
}
