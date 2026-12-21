package com.hbue.ordering.ai.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 回答用户反馈表映射（对应 {@code ai_db.ai_feedback}）。
 *
 * <p>表内只保存结构化评价（赞 1 / 踩 -1）与可选原因，不复制用户输入或模型回答正文。
 * {@code invocationId} 仅与 {@code ai_invocation_log.id} 保持逻辑关联，不建数据库外键，
 * 以便调用审计按时间归档后反馈统计仍可独立留存。</p>
 *
 * <p>唯一键 {@code (invocation_id, user_id)} 保障同一用户对同一次调用最多保留一条反馈，
 * 重复提交时通过幂等更新覆盖最新结论。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@Data
@TableName("ai_feedback")
public class AiFeedbackDO {

    /**
     * 自增主键。
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 关联的 {@code ai_invocation_log.id}。
     */
    @TableField("invocation_id")
    private Long invocationId;

    /**
     * 提交反馈的内部用户编号（取自已验签 JWT）。
     */
    @TableField("user_id")
    private Long userId;

    /**
     * 评价结果：1 为赞，-1 为踩。
     */
    @TableField("rating")
    private Integer rating;

    /**
     * 可选反馈原因说明，长度上限 500 字符。
     */
    @TableField("reason")
    private String reason;

    /**
     * 首次反馈时间。
     */
    @TableField("created_at")
    private LocalDateTime createdAt;
}
