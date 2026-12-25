package com.hbue.ordering.support.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.support.model.SupportTicketAiDraftDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 工单 AI 回复草稿数据访问。
 *
 * <p>全部业务值通过 {@code #{...}} 参数绑定。同一工单只保留一份最新草稿：
 * 生成新草稿时按唯一键 {@code ticket_id} 覆盖正文并把状态重置为 DRAFT；
 * 处理人完成公开回复后只把仍处于 DRAFT 的草稿标记为 SENT。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Mapper
public interface SupportTicketAiDraftMapper extends BaseMapper<SupportTicketAiDraftDO> {

    /**
     * 按工单内部主键查询最新草稿。
     *
     * @param ticketId support_ticket.id
     * @return 草稿行；未生成过返回 null
     */
    @Select("SELECT * FROM support_ticket_ai_draft WHERE ticket_id = #{ticketId} LIMIT 1")
    SupportTicketAiDraftDO byTicketRowId(@Param("ticketId") Long ticketId);

    /**
     * 写入或覆盖指定工单的最新草稿，状态固定重置为 DRAFT。
     *
     * @param row 草稿内容（draftContent 必须非空且不超过 1000 字）
     * @return 受影响行数
     */
    @Insert("""
            INSERT INTO support_ticket_ai_draft
                (ticket_id, draft_content, suggested_category, status,
                 prompt_version, model_name, created_by)
            VALUES (#{row.ticketId}, #{row.draftContent}, #{row.suggestedCategory}, 'DRAFT',
                    #{row.promptVersion}, #{row.modelName}, #{row.createdBy})
            ON DUPLICATE KEY UPDATE
                draft_content = VALUES(draft_content),
                suggested_category = VALUES(suggested_category),
                status = 'DRAFT',
                prompt_version = VALUES(prompt_version),
                model_name = VALUES(model_name),
                created_by = VALUES(created_by),
                sent_at = NULL,
                updated_at = CURRENT_TIMESTAMP(3)
            """)
    int upsertDraft(@Param("row") SupportTicketAiDraftDO row);

    /**
     * 工单发生人工公开回复后，把仍处于 DRAFT 的草稿标记为 SENT。
     *
     * <p>带 {@code status = 'DRAFT'} 条件保证并发重复回复或标记已关闭时不会覆盖终态；
     * 更新与公开回复在同一事务内执行，回复回滚时草稿状态同步回滚。</p>
     *
     * @param ticketId support_ticket.id
     * @return 受影响行数；0 表示无草稿或已被标记
     */
    @Update("""
            UPDATE support_ticket_ai_draft
            SET status = 'SENT', sent_at = NOW(3), updated_at = NOW(3)
            WHERE ticket_id = #{ticketId} AND status = 'DRAFT'
            """)
    int markSentByTicketRowId(@Param("ticketId") Long ticketId);
}
