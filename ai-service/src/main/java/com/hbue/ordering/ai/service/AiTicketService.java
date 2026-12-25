package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.dto.AiTicketDraftRequest;
import com.hbue.ordering.ai.dto.AiTicketDraftResponse;
import com.hbue.ordering.ai.dto.AiTicketIndexRequest;
import com.hbue.ordering.ai.dto.AiTicketIndexResponse;
import com.hbue.ordering.ai.dto.AiTicketSimilarItem;
import com.hbue.ordering.ai.dto.AiTicketSimilarRequest;

import java.util.List;

/**
 * 工单向量索引、相似候选召回与回复草稿生成能力。
 *
 * <p>边界约定：本服务只负责 Milvus 独立集合写入与向量/模型推理，不连接工单业务库、
 * 不判断处理人餐厅权限，也绝不修改工单分类或向学生发送回复。调用方 support-service
 * 必须在相似召回后回库复核操作者数据范围，并把草稿作为「待人工确认」内容处理。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
public interface AiTicketService {

    /**
     * 幂等写入或更新单条工单向量。
     *
     * <p>文本哈希、embedding 模型、维度与结构版本均未变化时跳过 embedding 与 Milvus 写入；
     * 否则按「先删登记与旧向量 → 写新向量 → upsert 登记」顺序执行，保证中途失败可由重试收敛。</p>
     *
     * @param request 工单索引请求（text 会被二次脱敏）
     * @return 是否实际重算向量及文档主键
     */
    AiTicketIndexResponse indexTicket(AiTicketIndexRequest request);

    /**
     * 从工单独立集合召回同类型相似候选。
     *
     * <p>为支持调用方剔除无权访问的餐厅工单，返回条数最多为期望条数的 recallMultiplier 倍
     * （且不超过服务端上限），调用方完成权限过滤后再截取最终展示条数。</p>
     *
     * @param request 相似检索请求
     * @return 候选列表（已排除 excludeTicketId），按相似度降序
     */
    List<AiTicketSimilarItem> similarTickets(AiTicketSimilarRequest request);

    /**
     * 批量删除工单向量与台账登记（用于账号注销/数据清理闭环）。
     *
     * @param ticketIds 工单公开 UUID 列表；空或 null 直接返回 0
     * @return 请求处理的文档条数
     */
    int deleteTickets(List<String> ticketIds);

    /**
     * 生成建议分类与回复草稿。
     *
     * <p>走 {@code ticket_assist} 场景配置、Prompt 版本、配额预留/结算、并发槽位、
     * 降级链与调用审计；不创建会话、不投递消息、不装配工具。输出只返回给调用方保存草稿。</p>
     *
     * @param request 草稿生成请求（含操作人编号与分类白名单）
     * @return 校验后的建议分类与回复草稿
     */
    AiTicketDraftResponse generateDraft(AiTicketDraftRequest request);
}
