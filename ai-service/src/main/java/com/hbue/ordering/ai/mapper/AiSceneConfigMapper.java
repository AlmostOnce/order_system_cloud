package com.hbue.ordering.ai.mapper;

import com.hbue.ordering.ai.model.AiSceneConfigDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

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
public interface AiSceneConfigMapper {

    /**
     * 按场景编码查询配置。
     *
     * @param sceneCode 场景编码
     * @return 场景配置；不存在时返回 null
     */
    @Select("SELECT * FROM ai_scene_config WHERE scene_code = #{sceneCode} LIMIT 1")
    AiSceneConfigDO selectBySceneCode(@Param("sceneCode") String sceneCode);
}
