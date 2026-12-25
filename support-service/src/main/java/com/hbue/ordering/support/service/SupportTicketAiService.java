package com.hbue.ordering.support.service;

import com.hbue.ordering.support.vo.SimilarTicketVO;
import com.hbue.ordering.support.vo.TicketAiDraftVO;
import com.hbue.ordering.support.vo.TicketIndexBackfillVO;

import java.util.List;

/**
 * 管理端工单 AI 辅助服务（S6 相似工单、建议分类与回复草稿）。
 *
 * <p>安全与合规边界：</p>
 * <ul>
 *   <li>目标工单访问前先按当前操作者角色与数据范围校验；</li>
 *   <li>相似候选即使来自向量库，也必须回查 support_ticket 并逐条通过
 *       SupportScopeService.requireAccessible，杜绝跨餐厅或跨类型泄露；</li>
 *   <li>草稿只落草稿表并返回给管理端页面，绝不调用 /reply 自动发送；</li>
 *   <li>向量索引同步失败不影响工单提交、补充、回复等既有业务。</li>
 * </ul>
 *
 * @author order-system
 * @date 2026-12-24
 */
public interface SupportTicketAiService {

    /**
     * 检索与指定工单相似的、当前处理人可见的历史工单。
     *
     * @param actor    管理端操作者
     * @param ticketId 当前工单公开 UUID
     * @param topK     期望条数，可空
     * @return 相似工单列表（按相似度降序，最多 topK 条）
     */
    List<SimilarTicketVO> similarTickets(SupportActor actor, String ticketId, Integer topK);

    /**
     * 查询指定工单当前保存的 AI 草稿。
     *
     * @param actor    管理端操作者
     * @param ticketId 当前工单公开 UUID
     * @return 草稿视图；从未生成或已被新回复覆盖查询不到时返回 null
     */
    TicketAiDraftVO getDraft(SupportActor actor, String ticketId);

    /**
     * 生成（或强制重新生成）指定工单的 AI 回复草稿与建议分类并落草稿表。
     *
     * <p>已存在 DRAFT 草稿且 {@code force=false} 时直接返回已有草稿（幂等防重复点击扣费）；
     * 已关闭工单拒绝生成新草稿。AI 或向量失败不会写入伪草稿。</p>
     *
     * @param actor    管理端操作者
     * @param ticketId 当前工单公开 UUID
     * @param force    是否忽略已有草稿强制重新生成
     * @return 保存后的草稿视图
     */
    TicketAiDraftVO generateDraft(SupportActor actor, String ticketId, boolean force);

    /**
     * 静默同步单条工单向量索引（供事务提交后异步监听器调用，任何异常只记日志不外抛）。
     *
     * @param ticketId 工单公开 UUID
     */
    void syncTicketIndexQuietly(String ticketId);

    /**
     * 管理端手动分批补齐存量工单向量索引。
     *
     * <p>按内部主键倒序扫描；索引进度由 ai_db 内容哈希幂等去重，未变化的工单不会重复 embedding。</p>
     *
     * @param actor    管理端操作者（仅总经理或系统管理员）
     * @param beforeId 上一批末尾工单内部主键，首页为 null
     * @param limit    本批条数，可空
     * @return 本批索引汇总
     */
    TicketIndexBackfillVO backfillIndex(SupportActor actor, Long beforeId, Integer limit);
}
