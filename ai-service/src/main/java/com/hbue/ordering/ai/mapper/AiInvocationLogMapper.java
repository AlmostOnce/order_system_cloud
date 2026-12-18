package com.hbue.ordering.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.ai.model.AiInvocationLogDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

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
     * 插入一条模型调用审计行。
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
    int insertRow(AiInvocationLogDO row);
}
