package com.hbue.ordering.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.ai.model.AiSceneConfigDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * AI 场景配置数据访问。
 *
 * <p>按唯一场景编码精确查询一行；SQL 使用参数绑定，场景编码只能来自服务端枚举，
 * 不接受客户端直接指定任意表值。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Mapper
public interface AiSceneConfigMapper extends BaseMapper<AiSceneConfigDO> {

    /**
     * 按场景编码查询配置。
     *
     * @param sceneCode 场景编码
     * @return 场景配置；不存在时返回 null
     */
    @Select("SELECT * FROM ai_scene_config WHERE scene_code = #{sceneCode} LIMIT 1")
    AiSceneConfigDO selectBySceneCode(@Param("sceneCode") String sceneCode);

    /**
     * 以行锁读取场景配置，用于串行化同一场景的 Prompt 启用操作。
     *
     * <p>仅归档旧 ACTIVE 再激活新版本不能阻止两个并发事务各自激活不同版本：
     * 后提交的事务可能看不到先提交事务刚激活的行，最终留下两个 ACTIVE。这里锁定
     * 场景配置这一稳定行，让同场景启用串行执行；必须在事务内调用，锁随事务提交释放。</p>
     *
     * @param sceneCode 场景编码
     * @return 场景配置；不存在时返回 null
     */
    @Select("SELECT * FROM ai_scene_config WHERE scene_code = #{sceneCode} FOR UPDATE")
    AiSceneConfigDO selectBySceneCodeForUpdate(@Param("sceneCode") String sceneCode);

    /**
     * 读取全部场景配置，供管理端列表展示。
     *
     * @return 场景配置列表，按场景编码排序
     */
    @Select("SELECT * FROM ai_scene_config ORDER BY scene_code")
    List<AiSceneConfigDO> selectAll();

    /**
     * 整行更新场景配置：启停状态与场景级运行参数一次写入。
     *
     * <p>三个数值参数传 {@code null} 表示该场景沿用全局默认；思考开关用 0/1 落库。
     * 只按场景编码更新既有行，不负责插入缺失场景。</p>
     *
     * @param sceneCode          场景编码；只接受服务端枚举中的稳定编码
     * @param enabled            1 启用、0 关闭
     * @param timeoutMs          场景超时（毫秒），可为空
     * @param maxUserConcurrency 单用户场景并发上限，可为空
     * @param sceneDailyTokens   单用户场景每日 token 上限，可为空
     * @param thinkingEnabled    思考开关：1 开启、0 关闭
     * @return 受影响行数；0 表示场景行不存在
     */
    @Update("UPDATE ai_scene_config SET enabled = #{enabled}, timeout_ms = #{timeoutMs}, "
            + "max_user_concurrency = #{maxUserConcurrency}, scene_daily_tokens = #{sceneDailyTokens}, "
            + "thinking_enabled = #{thinkingEnabled} WHERE scene_code = #{sceneCode}")
    int updateScene(@Param("sceneCode") String sceneCode,
                    @Param("enabled") int enabled,
                    @Param("timeoutMs") Integer timeoutMs,
                    @Param("maxUserConcurrency") Integer maxUserConcurrency,
                    @Param("sceneDailyTokens") Long sceneDailyTokens,
                    @Param("thinkingEnabled") int thinkingEnabled);
}
