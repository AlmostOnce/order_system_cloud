package com.hbue.ordering.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.ai.model.AiToolCallLogDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

/**
 * AI 只读工具调用审计数据访问。
 *
 * <p>只追加，不提供更新或删除方法；工具调用轨迹用于越权排查与耗时分析，
 * 属于不可变事实记录。所有业务值通过 {@code #{...}} 参数绑定写入，不拼接 SQL。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@Mapper
public interface AiToolCallLogMapper extends BaseMapper<AiToolCallLogDO> {

    /**
     * 插入一条工具调用审计行。
     *
     * @param row 审计行
     * @return 影响行数，正常插入为 1
     */
    @Insert("""
            INSERT INTO ai_tool_call_log
                (user_id, scene_code, tool_name, args_digest, duration_ms, status, error_code)
            VALUES (#{userId}, #{sceneCode}, #{toolName}, #{argsDigest}, #{durationMs},
                    #{status}, #{errorCode})
            """)
    int insertRow(AiToolCallLogDO row);
}
