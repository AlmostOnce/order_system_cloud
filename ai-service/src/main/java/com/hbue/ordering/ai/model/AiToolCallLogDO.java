package com.hbue.ordering.ai.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 只读工具调用审计实体，对应 {@code ai_db.ai_tool_call_log}。
 *
 * <p>每次工具执行追加一行，只记录工具名、参数摘要、耗时与结果状态；
 * 不保存下游完整响应，也不保存模型生成的原始参数全文。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@Data
@TableName("ai_tool_call_log")
public class AiToolCallLogDO {

    /**
     * 自增主键。
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 调用者内部用户编号，来自已验证 JWT。
     */
    private Long userId;

    /**
     * AI 场景编码。
     */
    private String sceneCode;

    /**
     * 工具名，例如 searchMenu。
     */
    private String toolName;

    /**
     * 参数摘要（截断后的工具关键入参），不含下游响应。
     */
    private String argsDigest;

    /**
     * 工具执行耗时（毫秒）。
     */
    private Integer durationMs;

    /**
     * 结果状态：SUCCESS / FAILED。
     */
    private String status;

    /**
     * 失败时的错误码，成功为空字符串。
     */
    private String errorCode;

    /**
     * 创建时间。
     */
    private LocalDateTime createdAt;
}
