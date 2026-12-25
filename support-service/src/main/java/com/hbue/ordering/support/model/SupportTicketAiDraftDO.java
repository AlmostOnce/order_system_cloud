package com.hbue.ordering.support.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工单 AI 回复草稿持久化对象。
 *
 * <p>映射 {@code support_db.support_ticket_ai_draft}。本表只是模型建议的暂存草稿，
 * 不是学生可见的消息；只有处理人确认后经 {@code /reply} 公开回复才会进入时间线并通知学生。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Data
@TableName("support_ticket_ai_draft")
public class SupportTicketAiDraftDO {

    /** 自增主键。 */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 工单内部主键（support_ticket.id），一工单一份最新草稿。 */
    private Long ticketId;

    /** 待人工确认的回复草稿正文（1~1000 字）。 */
    private String draftContent;

    /** 模型建议的分类编码（已过类型白名单校验），可为空串。 */
    private String suggestedCategory;

    /** 草稿状态：DRAFT 待处理、SENT 已人工公开回复。 */
    private String status;

    /** 生成所用 Prompt 版本号，可空。 */
    private Integer promptVersion;

    /** 实际生效的模型名。 */
    private String modelName;

    /** 最近一次生成草稿的处理人员工内部编号。 */
    private Long createdBy;

    /** 人工公开回复完成时间。 */
    private LocalDateTime sentAt;

    /** 首次生成时间。 */
    private LocalDateTime createdAt;

    /** 最近更新时间。 */
    private LocalDateTime updatedAt;
}
