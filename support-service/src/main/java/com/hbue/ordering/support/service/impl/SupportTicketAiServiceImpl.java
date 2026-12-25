package com.hbue.ordering.support.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.ticket.TicketTextSanitizer;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.support.assembler.SupportTicketViewAssembler;
import com.hbue.ordering.support.client.SupportAiTicketClient;
import com.hbue.ordering.support.client.vo.AiTicketDraftCommand;
import com.hbue.ordering.support.client.vo.AiTicketDraftResult;
import com.hbue.ordering.support.client.vo.AiTicketIndexCommand;
import com.hbue.ordering.support.client.vo.AiTicketIndexResult;
import com.hbue.ordering.support.client.vo.AiTicketSimilarHit;
import com.hbue.ordering.support.client.vo.AiTicketSimilarQuery;
import com.hbue.ordering.support.config.SupportTicketAiProperties;
import com.hbue.ordering.support.mapper.SupportTicketAiDraftMapper;
import com.hbue.ordering.support.mapper.SupportTicketMapper;
import com.hbue.ordering.support.mapper.SupportTicketMessageMapper;
import com.hbue.ordering.support.model.SupportTicketAiDraftDO;
import com.hbue.ordering.support.model.SupportTicketDO;
import com.hbue.ordering.support.model.SupportTicketMessageDO;
import com.hbue.ordering.support.service.SupportActor;
import com.hbue.ordering.support.service.SupportScope;
import com.hbue.ordering.support.service.SupportScopeService;
import com.hbue.ordering.support.service.SupportTicketAiService;
import com.hbue.ordering.support.support.SupportCategory;
import com.hbue.ordering.support.support.SupportRole;
import com.hbue.ordering.support.support.SupportStatus;
import com.hbue.ordering.support.support.SupportType;
import com.hbue.ordering.support.vo.SimilarTicketVO;
import com.hbue.ordering.support.vo.TicketAiDraftVO;
import com.hbue.ordering.support.vo.TicketIndexBackfillVO;
import feign.FeignException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 管理端工单 AI 辅助实现。
 *
 * <p>权限口径完全复用 {@link SupportScopeService#requireAccessible}：候选列表过滤时
 * 捕获该方法的 403/404 业务异常并跳过该条候选，做到与详情/队列「同角色、同类型、同餐厅」
 * 的判定一字不差，不另写一套容易漂移的范围规则。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Service
public class SupportTicketAiServiceImpl implements SupportTicketAiService {

    /** 日志只记录工单 ID 与异常类型/HTTP 状态，不记录问题或回复正文。 */
    private static final Logger log = LoggerFactory.getLogger(SupportTicketAiServiceImpl.class);

    /** 拼接向量文本时纳入的最近学生补充条数上限。 */
    private static final int MAX_SUPPLEMENTS_IN_VECTOR = 3;

    /** 每条学生补充进入向量文本的截断长度。 */
    private static final int MAX_SUPPLEMENT_CHARS = 200;

    /** 列表展示的问题摘要长度上限。 */
    private static final int DISPLAY_DESCRIPTION_CHARS = 200;

    /** 相似参考与列表展示的员工公开回复摘要长度上限。 */
    private static final int STAFF_REPLY_SNIPPET_CHARS = 300;

    private final SupportTicketMapper ticketMapper;
    private final SupportTicketMessageMapper messageMapper;
    private final SupportTicketAiDraftMapper draftMapper;
    private final SupportScopeService scopeService;
    private final SupportTicketViewAssembler viewAssembler;
    private final SupportAiTicketClient aiClient;
    private final SupportTicketAiProperties properties;
    private final String internalToken;

    /**
     * 创建工单 AI 辅助服务。
     */
    public SupportTicketAiServiceImpl(SupportTicketMapper ticketMapper,
                                      SupportTicketMessageMapper messageMapper,
                                      SupportTicketAiDraftMapper draftMapper,
                                      SupportScopeService scopeService,
                                      SupportTicketViewAssembler viewAssembler,
                                      SupportAiTicketClient aiClient,
                                      SupportTicketAiProperties properties,
                                      @Value("${internal.scope.token:}") String internalToken) {
        this.ticketMapper = ticketMapper;
        this.messageMapper = messageMapper;
        this.draftMapper = draftMapper;
        this.scopeService = scopeService;
        this.viewAssembler = viewAssembler;
        this.aiClient = aiClient;
        this.properties = properties;
        this.internalToken = internalToken;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<SimilarTicketVO> similarTickets(SupportActor actor, String ticketId, Integer topK) {
        requireEnabled();
        SupportTicketDO ticket = ticketMapper.byTicketId(ticketId);
        if (ticket == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "工单不存在");
        }
        // 整个相似检索只解析一次操作者范围：范围服务失败会抛 503，绝不以空范围放行。
        SupportScope scope = scopeService.resolve(actor.userId());
        scopeService.requireAccessible(actor, scope, ticket);
        int limit = topK == null ? properties.getSimilarDefaultTopK()
                : Math.max(1, Math.min(topK, properties.getSimilarMaxTopK()));

        String problemText = buildProblemText(ticket);
        List<AiTicketSimilarHit> candidates = recallSimilarCandidates(problemText, ticket, limit);
        if (candidates.isEmpty()) {
            return List.of();
        }

        // 批量回查候选工单实体，保留向量召回顺序，再逐条复核当前操作者的可见范围。
        List<String> candidateIds = candidates.stream()
                .map(AiTicketSimilarHit::ticketId)
                .filter(id -> id != null && !id.equals(ticket.getTicketId()))
                .distinct()
                .toList();
        if (candidateIds.isEmpty()) {
            return List.of();
        }
        Map<String, SupportTicketDO> loaded = ticketMapper.byTicketIds(candidateIds).stream()
                .collect(Collectors.toMap(SupportTicketDO::getTicketId, Function.identity(), (a, b) -> a));

        List<SimilarTicketVO> result = new ArrayList<>(limit);
        for (AiTicketSimilarHit hit : candidates) {
            SupportTicketDO other = loaded.get(hit.ticketId());
            // 排除自身、已不存在的工单、类型不一致以及操作者无权访问的工单。
            if (other == null || other.getTicketId().equals(ticket.getTicketId())
                    || !ticket.getType().equals(other.getType())) {
                continue;
            }
            if (!canAccess(actor, scope, other)) {
                continue;
            }
            result.add(toSimilarVO(other, hit.similarity()));
            if (result.size() >= limit) {
                break;
            }
        }
        return List.copyOf(result);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public TicketAiDraftVO getDraft(SupportActor actor, String ticketId) {
        SupportTicketDO ticket = requireAccessibleTicket(actor, ticketId);
        SupportTicketAiDraftDO row = draftMapper.byTicketRowId(ticket.getId());
        return row == null ? null : toDraftVO(ticket, row);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public TicketAiDraftVO generateDraft(SupportActor actor, String ticketId, boolean force) {
        requireEnabled();
        SupportTicketDO ticket = requireAccessibleTicket(actor, ticketId);
        if (SupportStatus.CLOSED.getCode().equals(ticket.getStatus())) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "反馈已关闭，无法生成草稿");
        }
        SupportTicketAiDraftDO existing = draftMapper.byTicketRowId(ticket.getId());
        if (!force && existing != null && "DRAFT".equals(existing.getStatus())) {
            return toDraftVO(ticket, existing);
        }

        SupportType type = SupportType.findByCode(ticket.getType());
        // 从 SupportCategory 枚举生成当前类型的唯一分类白名单（OTHER 在两类中编码相同但按类型过滤后唯一）。
        Map<String, AiTicketDraftCommand.CategoryOption> optionMap = new LinkedHashMap<>();
        for (SupportCategory category : SupportCategory.values()) {
            if (category.getType() == type) {
                optionMap.putIfAbsent(category.getCode(),
                        new AiTicketDraftCommand.CategoryOption(category.getCode(), category.getLabel()));
            }
        }
        List<AiTicketDraftCommand.CategoryOption> options = List.copyOf(optionMap.values());

        // 相似参考失败时降级为「无相似参考」，不阻断基于本工单问题的草稿生成。
        List<AiTicketDraftCommand.SimilarReference> references = safeSimilarReferences(actor, ticketId);

        String problemText = buildProblemText(ticket);
        AiTicketDraftCommand command = new AiTicketDraftCommand(
                actor.userId(), ticket.getType(), ticket.getCategory(),
                options, problemText, references);
        requireInternalToken();
        AiTicketDraftResult aiResult;
        try {
            ApiResponse<AiTicketDraftResult> response = aiClient.draft(internalToken, command);
            if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
                throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE,
                        response == null || response.getMessage() == null
                                ? "AI 草稿生成失败，请稍后重试或手动回复" : response.getMessage());
            }
            aiResult = response.getData();
        } catch (BusinessException exception) {
            throw exception;
        } catch (FeignException exception) {
            log.warn("调用 AI 工单草稿接口失败，ticketId={}，httpStatus={}", ticketId, exception.status());
            if (exception.status() == 429) {
                throw new BusinessException(CommonErrorCode.TOO_MANY_REQUESTS, "AI 额度或并发已达上限，请稍后再试");
            }
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "AI 草稿生成失败，请稍后重试或手动回复");
        } catch (RuntimeException exception) {
            log.warn("调用 AI 工单草稿接口异常，ticketId={}，exceptionType={}",
                    ticketId, exception.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "AI 草稿生成失败，请稍后重试或手动回复");
        }

        if (aiResult == null || aiResult.draftReply() == null || aiResult.draftReply().isBlank()) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "AI 未返回可用草稿，请稍后重试或手动回复");
        }
        String draftContent = TicketTextSanitizer.limitUtf16Length(aiResult.draftReply().strip(), 1000);
        String suggestedCategory = normalizeSuggestedCategory(type, aiResult.suggestedCategory());

        SupportTicketAiDraftDO row = new SupportTicketAiDraftDO();
        row.setTicketId(ticket.getId());
        row.setDraftContent(draftContent);
        row.setSuggestedCategory(suggestedCategory);
        row.setPromptVersion(aiResult.promptVersion());
        row.setModelName(aiResult.model() == null ? "" : TicketTextSanitizer.limitUtf16Length(aiResult.model(), 128));
        row.setCreatedBy(actor.userId());
        // upsertDraft 的 SQL 会将既有记录重置为 DRAFT 并清空 sent_at，这里同步内存状态以便直接返回最新结果。
        row.setStatus("DRAFT");
        row.setSentAt(null);
        draftMapper.upsertDraft(row);

        log.info("管理端生成工单 AI 草稿，ticketId={}，operatorId={}，promptVersion={}",
                ticketId, actor.userId(), row.getPromptVersion());
        // 直接用刚落库的内存对象组装视图：避免多一次查询，也避免主从延迟或并发覆盖时读回旧草稿内容。
        return toDraftVO(ticket, row);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void syncTicketIndexQuietly(String ticketId) {
        if (!properties.isEnabled() || ticketId == null || ticketId.isBlank()) {
            return;
        }
        try {
            SupportTicketDO ticket = ticketMapper.byTicketId(ticketId);
            if (ticket == null) {
                return;
            }
            syncTicketIndex(ticket);
        } catch (RuntimeException exception) {
            // 索引是增强能力：Milvus、embedding 或网络异常只记日志，由下次变更或手动补索引补偿。
            log.warn("工单向量自动索引跳过，ticketId={}，exceptionType={}",
                    ticketId, exception.getClass().getSimpleName());
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public TicketIndexBackfillVO backfillIndex(SupportActor actor, Long beforeId, Integer limit) {
        if (!actor.hasRole(SupportRole.SYSTEM_ADMIN) && !actor.hasRole(SupportRole.GENERAL_MANAGER)) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN, "仅系统管理员或总经理可触发批量索引");
        }
        if (!properties.isEnabled()) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "工单 AI 功能未开启");
        }
        int pageSize = limit == null ? properties.getIndexSyncBatchSize()
                : Math.max(1, Math.min(limit, 100));
        List<SupportTicketDO> rows = ticketMapper.pageRecentForIndex(beforeId, pageSize + 1);
        boolean hasMore = rows.size() > pageSize;
        if (hasMore) {
            rows = new ArrayList<>(rows.subList(0, pageSize));
        }

        int changed = 0;
        int unchanged = 0;
        int failed = 0;
        for (SupportTicketDO ticket : rows) {
            try {
                if (syncTicketIndex(ticket)) {
                    changed++;
                } else {
                    unchanged++;
                }
            } catch (RuntimeException exception) {
                failed++;
            }
        }
        Long nextBeforeId = hasMore && !rows.isEmpty() ? rows.get(rows.size() - 1).getId() : null;
        return new TicketIndexBackfillVO(rows.size(), changed, unchanged, failed, nextBeforeId, hasMore);
    }

    /**
     * 同步单条工单到 ai-service 向量索引。
     *
     * @return true 表示本次重算了向量；false 表示内容未变跳过
     */
    private boolean syncTicketIndex(SupportTicketDO ticket) {
        String text = buildProblemText(ticket);
        if (text.isBlank()) {
            return false;
        }
        requireInternalToken();
        AiTicketIndexCommand command = new AiTicketIndexCommand(ticket.getTicketId(), ticket.getId(),
                ticket.getWindowId(), ticket.getType(), ticket.getRestaurantId(), text);
        ApiResponse<AiTicketIndexResult> response = aiClient.index(internalToken, command);
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                || response.getData() == null) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "工单向量索引写入失败");
        }
        return response.getData().changed();
    }

    /** 拼装「分类标签 + 脱敏描述 + 最近学生补充」并统一脱敏与限长。 */
    private String buildProblemText(SupportTicketDO ticket) {
        StringBuilder sb = new StringBuilder();
        sb.append("分类：").append(SupportCategory.labelOf(ticket.getType(), ticket.getCategory()))
                .append('\n').append(TicketTextSanitizer.sanitize(ticket.getDescription()));
        List<SupportTicketMessageDO> supplements =
                messageMapper.selectRecentCustomerMessages(ticket.getId(), MAX_SUPPLEMENTS_IN_VECTOR);
        if (supplements != null && !supplements.isEmpty()) {
            // SQL 查出的是倒序（最新在前），展示给模型时反转为正序更符合叙事逻辑。
            for (int i = supplements.size() - 1; i >= 0; i--) {
                String text = TicketTextSanitizer.sanitizeBounded(
                        supplements.get(i).getContent(), MAX_SUPPLEMENT_CHARS);
                if (!text.isBlank()) {
                    sb.append("\n补充：").append(text);
                }
            }
        }
        return TicketTextSanitizer.limitUtf16Length(sb.toString(), properties.getIndexTextMaxChars());
    }

    /** 调用向量相似召回并收敛异常文案。 */
    private List<AiTicketSimilarHit> recallSimilarCandidates(String problemText, SupportTicketDO ticket, int limit) {
        requireInternalToken();
        try {
            ApiResponse<List<AiTicketSimilarHit>> response = aiClient.similar(internalToken,
                    new AiTicketSimilarQuery(problemText, ticket.getType(),
                            ticket.getTicketId(), limit, null));
            if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
                throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "相似工单检索暂不可用");
            }
            return response.getData() == null ? List.of() : response.getData();
        } catch (BusinessException exception) {
            throw exception;
        } catch (FeignException exception) {
            log.warn("调用相似工单检索失败，ticketId={}，httpStatus={}", ticket.getTicketId(), exception.status());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "相似工单检索暂不可用");
        } catch (RuntimeException exception) {
            log.warn("相似工单检索异常，ticketId={}，exceptionType={}",
                    ticket.getTicketId(), exception.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "相似工单检索暂不可用");
        }
    }

    /** 生成草稿时尽力获取相似参考；向量库不可用时不阻塞草稿主流程。 */
    private List<AiTicketDraftCommand.SimilarReference> safeSimilarReferences(SupportActor actor, String ticketId) {
        if (properties.getDraftSimilarTopK() <= 0) {
            return List.of();
        }
        try {
            return similarTickets(actor, ticketId, properties.getDraftSimilarTopK()).stream()
                    .map(vo -> new AiTicketDraftCommand.SimilarReference(
                            vo.categoryLabel(), vo.description(), vo.latestStaffReply()))
                    .toList();
        } catch (RuntimeException exception) {
            log.warn("生成草稿时跳过相似参考，ticketId={}，exceptionType={}",
                    ticketId, exception.getClass().getSimpleName());
            return List.of();
        }
    }

    /** 转换相似工单视图（调用前已确认操作者可见）。 */
    private SimilarTicketVO toSimilarVO(SupportTicketDO other, double similarity) {
        SupportType type = SupportType.findByCode(other.getType());
        SupportStatus status = SupportStatus.findByCode(other.getStatus());
        SupportTicketMessageDO lastReply = messageMapper.selectLatestStaffPublicReply(other.getId());
        String replySnippet = lastReply == null ? ""
                : TicketTextSanitizer.sanitizeBounded(lastReply.getContent(), STAFF_REPLY_SNIPPET_CHARS);
        return new SimilarTicketVO(other.getTicketId(), viewAssembler.displayNo(other.getTicketId()),
                other.getType(), type == null ? other.getType() : type.getLabel(),
                other.getCategory(), SupportCategory.labelOf(other.getType(), other.getCategory()),
                other.getStatus(), status == null ? other.getStatus() : status.getLabel(),
                similarity, TicketTextSanitizer.sanitizeBounded(other.getDescription(), DISPLAY_DESCRIPTION_CHARS),
                replySnippet, other.getCreatedAt());
    }

    private TicketAiDraftVO toDraftVO(SupportTicketDO ticket, SupportTicketAiDraftDO row) {
        String suggestedCode = normalizeSuggestedCategory(
                SupportType.findByCode(ticket.getType()), row.getSuggestedCategory());
        String suggestedLabel = suggestedCode.isEmpty() ? ""
                : SupportCategory.labelOf(ticket.getType(), suggestedCode);
        return new TicketAiDraftVO(ticket.getTicketId(), row.getDraftContent(), suggestedCode, suggestedLabel,
                row.getStatus(), row.getPromptVersion(), row.getModelName(),
                row.getCreatedAt(), row.getUpdatedAt(), row.getSentAt());
    }

    private String normalizeSuggestedCategory(SupportType type, String code) {
        if (type == null || code == null || code.isBlank()) {
            return "";
        }
        SupportCategory category = SupportCategory.findByTypeAndCode(type, code.trim());
        return category == null ? "" : category.getCode();
    }

    /** 读取目标工单并强制校验当前操作者权限（403/404 直接外抛）。 */
    private SupportTicketDO requireAccessibleTicket(SupportActor actor, String ticketId) {
        SupportTicketDO ticket = ticketMapper.byTicketId(ticketId);
        if (ticket == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "工单不存在");
        }
        SupportScope scope = scopeService.resolve(actor.userId());
        scopeService.requireAccessible(actor, scope, ticket);
        return ticket;
    }

    /** 判断候选工单是否对操作者可见：直接复用 scopeService.requireAccessible 的精确规则。 */
    private boolean canAccess(SupportActor actor, SupportScope scope, SupportTicketDO ticket) {
        try {
            scopeService.requireAccessible(actor, scope, ticket);
            return true;
        } catch (BusinessException exception) {
            return false;
        }
    }

    private void requireEnabled() {
        if (!properties.isEnabled()) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "工单 AI 功能未开启");
        }
    }

    private void requireInternalToken() {
        if (internalToken == null || internalToken.isBlank()) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "内部调用凭据未配置");
        }
    }
}
