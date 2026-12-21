package com.hbue.ordering.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.ai.model.AiInvocationLogDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 模型调用审计数据访问。
 *
 * <p>只追加，不提供更新或删除方法；调用日志是成本与故障分析的事实记录。所有
 * 业务值通过 {@code #{...}} 参数绑定写入，不拼接 SQL。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Mapper
public interface AiInvocationLogMapper extends BaseMapper<AiInvocationLogDO> {

    /**
     * 插入一条模型调用审计行并回填自增主键。
     *
     * <p>回填主键用于把 {@code invocationId} 返回给调用方，供用户对该次回答提交
     * 赞/踩反馈时建立逻辑关联；插入失败时上层服务仍会吞异常，不阻断对话。</p>
     *
     * @param row 审计行
     * @return 影响行数，正常插入为 1
     */
    @Insert("""
            INSERT INTO ai_invocation_log
                (user_id, request_id, trace_id, scene_code, provider, model, prompt_version,
                 input_tokens, output_tokens, total_tokens, duration_ms, status, error_code)
            VALUES (#{userId}, #{requestId}, #{traceId}, #{sceneCode}, #{provider}, #{model},
                    #{promptVersion}, #{inputTokens}, #{outputTokens}, #{totalTokens},
                    #{durationMs}, #{status}, #{errorCode})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertRow(AiInvocationLogDO row);

    /**
     * 按主键读取反馈校验所需的最小调用字段。
     *
     * <p>仅查询归属校验与状态判定所需列，不读取无关的追踪字段；调用记录不存在时
     * 返回 null，由服务层转换为 404。</p>
     *
     * @param id 调用审计主键
     * @return 最小调用记录；不存在时为 null
     */
    @Select("""
            SELECT id, user_id, scene_code, provider, model, status
            FROM ai_invocation_log
            WHERE id = #{id}
            LIMIT 1
            """)
    AiInvocationLogDO selectByIdForFeedback(@Param("id") long id);
}
