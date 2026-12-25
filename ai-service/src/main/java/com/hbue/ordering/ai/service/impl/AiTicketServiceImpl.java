package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiTicketProperties;
import com.hbue.ordering.ai.config.AiTicketVectorStoreConfig.TicketStore;
import com.hbue.ordering.ai.dto.AiTicketDraftRequest;
import com.hbue.ordering.ai.dto.AiTicketDraftResponse;
import com.hbue.ordering.ai.dto.AiTicketIndexRequest;
import com.hbue.ordering.ai.dto.AiTicketIndexResponse;
import com.hbue.ordering.ai.dto.AiTicketSimilarItem;
import com.hbue.ordering.ai.dto.AiTicketSimilarRequest;
import com.hbue.ordering.ai.mapper.AiSceneConfigMapper;
import com.hbue.ordering.ai.mapper.AiVectorDocumentMapper;
import com.hbue.ordering.ai.model.AiSceneConfigDO;
import com.hbue.ordering.ai.model.AiTokenUsage;
import com.hbue.ordering.ai.model.AiVectorDocumentDO;
import com.hbue.ordering.ai.service.AiChatGateway;
import com.hbue.ordering.ai.service.AiConcurrencyLimiter;
import com.hbue.ordering.ai.service.AiInputGuard;
import com.hbue.ordering.ai.service.AiInvocationLogService;
import com.hbue.ordering.ai.service.AiModelCatalog;
import com.hbue.ordering.ai.service.AiPromptTemplateService;
import com.hbue.ordering.ai.service.AiQuotaService;
import com.hbue.ordering.ai.service.AiTicketService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.ai.support.AiPromptTemplateRenderer;
import com.hbue.ordering.ai.support.AiScene;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.ticket.TicketTextSanitizer;
import com.hbue.ordering.common.redis.ScheduledTaskLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 工单向量与 AI 草稿服务实现。
 *
 * <p>台账直接复用 {@code ai_vector_document}：集合名为独立的工单集合，
 * {@code source_type='support_ticket'}，{@code doc_id} 为 36 位工单公开 UUID，
 * 因此 ai_db 无需新建表，也不会与菜单或知识库块冲突。</p>
 *
 * <p>向量与数据库不组成同一事务：重算时先删登记行再删旧向量、写新向量，最后 upsert 登记。
 * 若中途失败，登记行为空或仍是旧哈希，下一次同步仍会重算，不会把半写状态误判为已同步。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Service
public class AiTicketServiceImpl implements AiTicketService {

    /** 日志只记录工单 ID、模型、耗时与异常类型，不记录工单正文。 */
    private static final Logger log = LoggerFactory.getLogger(AiTicketServiceImpl.class);

    /** ai_vector_document 中工单来源类型的固定取值。 */
    private static final String SOURCE_TYPE = "support_ticket";

    /** 向量文本与 metadata 结构版本；拼接规则变化时递增以触发全量重建。 */
    private static final String SCHEMA_VERSION = "ticket_v1";

    /** 单次内部召回候选的硬上限，防止放大倍数造成 Milvus 单次扫描过大。 */
    private static final int MAX_RECALL_CANDIDATES = 100;

    /** 公开回复正文的业务上限（与 support_reply.content 1~1000 字约束一致）。 */
    private static final int MAX_DRAFT_REPLY_CHARS = 1000;

    /** Jackson 3（Spring Boot 4）JSON 解析器，只解析 Map 后逐字段校验。 */
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final AiTicketProperties properties;
    private final ObjectProvider<TicketStore> stores;
    private final AiVectorDocumentMapper registry;
    private final AiModelCatalog modelCatalog;
    private final ScheduledTaskLock locks;
    private final AiChatGateway chatGateway;
    private final AiSceneConfigMapper sceneConfigMapper;
    private final AiPromptTemplateService promptTemplateService;
    private final AiPromptTemplateRenderer promptRenderer;
    private final AiQuotaService quotaService;
    private final AiConcurrencyLimiter concurrencyLimiter;
    private final AiInvocationLogService invocationLogService;
    private final AiInputGuard inputGuard;
    private final AiMetrics metrics;

    /**
     * 创建工单 AI 服务。
     */
    public AiTicketServiceImpl(AiTicketProperties properties,
                               ObjectProvider<TicketStore> stores,
                               AiVectorDocumentMapper registry,
                               AiModelCatalog modelCatalog,
                               ScheduledTaskLock locks,
                               AiChatGateway chatGateway,
                               AiSceneConfigMapper sceneConfigMapper,
                               AiPromptTemplateService promptTemplateService,
                               AiPromptTemplateRenderer promptRenderer,
                               AiQuotaService quotaService,
                               AiConcurrencyLimiter concurrencyLimiter,
                               AiInvocationLogService invocationLogService,
                               AiInputGuard inputGuard,
                               AiMetrics metrics) {
        this.properties = properties;
        this.stores = stores;
        this.registry = registry;
        this.modelCatalog = modelCatalog;
        this.locks = locks;
        this.chatGateway = chatGateway;
        this.sceneConfigMapper = sceneConfigMapper;
        this.promptTemplateService = promptTemplateService;
        this.promptRenderer = promptRenderer;
        this.quotaService = quotaService;
        this.concurrencyLimiter = concurrencyLimiter;
        this.invocationLogService = invocationLogService;
        this.inputGuard = inputGuard;
        this.metrics = metrics;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public AiTicketIndexResponse indexTicket(AiTicketIndexRequest request) {
        requireEnabled();
        String type = normalizeType(request.type());
        String ticketId = normalizeTicketId(request.ticketId());
        // 二次脱敏兜底：即使上游漏脱敏，进入 Milvus 与账本的也只有清洗后的文本。
        String cleanText = TicketTextSanitizer.sanitizeBounded(
                request.text(), properties.getMaxIndexTextChars());
        if (cleanText.isBlank()) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "工单索引文本为空");
        }
        String contentHash = sha256(cleanText);
        String model = modelCatalog.embeddingModel();
        int dimension = modelCatalog.embeddingDimension();

        // 未变化快速路径：避免重复 embedding（本地 CPU embedding 单次约 0.1~1s）。
        AiVectorDocumentDO existing = registry.selectByDocId(properties.getCollectionName(), ticketId);
        if (isUpToDate(existing, contentHash, model, dimension)) {
            return new AiTicketIndexResponse(false, ticketId);
        }

        TicketStore store = requireStore();
        String lockKey = "ai-ticket-index:" + ticketId;
        try (ScheduledTaskLock.Lease lease = locks.tryAcquire(
                lockKey, Duration.ofSeconds(properties.getLockLeaseSeconds()))) {
            if (lease == null) {
                // 并发同步同一工单或 Redis 不可用时本轮跳过，由后续触发或人工重试收敛。
                throw new BusinessException(AiErrorCode.VECTOR_SYNC_FAILED, "工单索引正在更新，请稍后重试");
            }
            existing = registry.selectByDocId(properties.getCollectionName(), ticketId);
            if (isUpToDate(existing, contentHash, model, dimension)) {
                return new AiTicketIndexResponse(false, ticketId);
            }

            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("sourceType", SOURCE_TYPE);
            metadata.put("ticketId", ticketId);
            metadata.put("type", type);
            if (request.restaurantId() != null) {
                metadata.put("restaurantId", request.restaurantId());
            }
            if (request.windowId() != null) {
                metadata.put("windowId", request.windowId());
            }
            metadata.put("contentHash", contentHash);
            metadata.put("embeddingModel", model);
            metadata.put("embeddingDimension", (long) dimension);
            metadata.put("schemaVersion", SCHEMA_VERSION);
            metadata.put("updatedAt", Instant.now().toString());

            Document document = Document.builder()
                    .id(ticketId).text(cleanText).metadata(metadata).build();
            try {
                // 先让旧登记失效：如果随后 Milvus 写入失败，登记缺失会在下次触发时再次尝试。
                registry.deleteByDocIds(properties.getCollectionName(), List.of(ticketId));
                store.store().delete(List.of(ticketId));
                store.store().add(List.of(document));

                AiVectorDocumentDO row = new AiVectorDocumentDO();
                row.setCollectionName(properties.getCollectionName());
                row.setSourceType(SOURCE_TYPE);
                row.setSourceId(request.sourceId());
                row.setWindowId(request.windowId());
                row.setDocId(ticketId);
                row.setContentHash(contentHash);
                row.setEmbeddingModel(model);
                row.setEmbeddingDimension(dimension);
                row.setSchemaVersion(SCHEMA_VERSION);
                registry.upsert(row);
            } catch (RuntimeException exception) {
                log.warn("工单向量索引失败，ticketId={}，exceptionType={}",
                        ticketId, exception.getClass().getSimpleName());
                throw exception instanceof BusinessException
                        ? exception
                        : new BusinessException(AiErrorCode.VECTOR_SYNC_FAILED, "工单向量写入失败，请稍后重试");
            }
            return new AiTicketIndexResponse(true, ticketId);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<AiTicketSimilarItem> similarTickets(AiTicketSimilarRequest request) {
        requireEnabled();
        String type = normalizeType(request.type());
        String queryText = TicketTextSanitizer.sanitizeBounded(
                request.text(), properties.getMaxIndexTextChars());
        if (queryText.isBlank()) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "相似工单查询文本为空");
        }
        int limit = request.topK() == null
                ? properties.getDefaultTopK()
                : Math.min(Math.max(1, request.topK()), properties.getMaxTopK());
        double threshold = request.minSimilarity() == null
                ? properties.getMinSimilarity() : request.minSimilarity();
        if (!Double.isFinite(threshold) || threshold < 0 || threshold > 1) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "相似度阈值不合法");
        }
        // 多召回候选供 support-service 剔除越权餐厅工单，避免权限过滤后结果过少。
        int recallSize = Math.min(MAX_RECALL_CANDIDATES, limit * properties.getRecallMultiplier());
        TicketStore store = requireStore();

        FilterExpressionBuilder filters = new FilterExpressionBuilder();
        var condition = filters.and(
                filters.eq("sourceType", SOURCE_TYPE),
                filters.eq("type", type));
        List<Document> hits;
        try {
            hits = store.store().similaritySearch(SearchRequest.builder()
                    .query(queryText)
                    .topK(recallSize)
                    .similarityThreshold(threshold)
                    .filterExpression(condition.build())
                    .build());
        } catch (RuntimeException exception) {
            log.warn("工单相似向量召回失败，exceptionType={}", exception.getClass().getSimpleName());
            throw new BusinessException(AiErrorCode.VECTOR_UNAVAILABLE, "相似工单检索暂不可用");
        }
        if (hits == null || hits.isEmpty()) {
            return List.of();
        }
        String excludeId = request.excludeTicketId() == null ? null : request.excludeTicketId().trim();
        List<AiTicketSimilarItem> items = new ArrayList<>();
        for (Document hit : hits) {
            Map<String, Object> meta = hit.getMetadata();
            if (meta == null || !(meta.get("ticketId") instanceof String hitTicketId)
                    || hitTicketId.isBlank() || hitTicketId.equals(excludeId)) {
                continue;
            }
            Long restaurantId = meta.get("restaurantId") instanceof Number num ? num.longValue() : null;
            String text = TicketTextSanitizer.truncateCodePoints(
                    hit.getText() == null ? "" : hit.getText(), properties.getMaxHitTextChars());
            double score = hit.getScore() == null ? 0.0 : hit.getScore();
            items.add(new AiTicketSimilarItem(hitTicketId, type, restaurantId, text, score));
        }
        return List.copyOf(items);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public int deleteTickets(List<String> ticketIds) {
        if (ticketIds == null || ticketIds.isEmpty()) {
            return 0;
        }
        // 去重并只保留合法长度主键，避免超长 IN 条件。
        List<String> ids = ticketIds.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty() && s.length() <= 36)
                .distinct()
                .limit(500)
                .toList();
        if (ids.isEmpty()) {
            return 0;
        }
        TicketStore store = requireStore();
        store.store().delete(ids);
        registry.deleteByDocIds(properties.getCollectionName(), ids);
        return ids.size();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public AiTicketDraftResponse generateDraft(AiTicketDraftRequest request) {
        AiScene scene = AiScene.TICKET_ASSIST;
        String normalizedType = normalizeType(request.ticketType());

        // 分类白名单去重并保持顺序：模型返回的 categoryCode 必须落在这个集合内。
        Map<String, String> allowed = new LinkedHashMap<>();
        for (AiTicketDraftRequest.CategoryOption option : request.allowedCategories()) {
            if (option != null && option.code() != null && !option.code().isBlank()) {
                allowed.putIfAbsent(option.code().trim(), option.label().trim());
            }
        }
        if (allowed.isEmpty()) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "允许分类白名单不能为空");
        }

        // 工单正文先做强脱敏（手机号/证件号/邮箱/长编号），再按草稿场景上限清洗与边界校验。
        String cleanProblem = TicketTextSanitizer.sanitize(request.problemText());
        String guardedProblem = inputGuard.prepare(cleanProblem, properties.getMaxDraftInputChars());

        String categoryOptionsText = buildCategoryOptionsText(allowed, request.currentCategory());
        String similarText = buildSimilarReferencesText(request.similarReferences());

        AiSceneConfigDO sceneConfig = sceneConfigMapper.selectBySceneCode(scene.getCode());
        if (sceneConfig == null || !sceneConfig.isEnabledFlag()) {
            log.warn("AI 场景未开启或缺少配置，scene={}", scene.getCode());
            throw new BusinessException(AiErrorCode.SCENE_DISABLED);
        }

        long userId = request.operatorUserId();
        AiQuotaService.QuotaReservation reservation =
                quotaService.reserve(userId, scene.getCode(), sceneConfig.getSceneDailyTokens());
        boolean settled = false;
        try {
            AiPromptTemplateService.ActivePrompt prompt = promptTemplateService.requireActive(scene);
            String rendered = promptRenderer.render(prompt.content(), Map.of(
                    "ticket_type_label", "SOFTWARE".equals(normalizedType) ? "软件问题" : "用餐问题",
                    "category_options", categoryOptionsText,
                    "similar_tickets", similarText));
            String systemPrompt = inputGuard.systemPrompt(rendered);
            List<Message> messages = List.of(
                    new SystemMessage(systemPrompt),
                    new UserMessage(inputGuard.wrapForModel(guardedProblem)));

            String provider = modelCatalog.provider();
            String model = modelCatalog.model();
            long startedAt = System.nanoTime();
            ChatResponse response;
            try (AiConcurrencyLimiter.Slot slot =
                         concurrencyLimiter.acquire(userId, sceneConfig.getMaxUserConcurrency())) {
                // 不装配任何业务工具：草稿只基于已提供的脱敏问题与相似参考。
                AiChatGateway.Result result = chatGateway.call(messages,
                        new AiChatGateway.CallContext(userId, scene.getCode(), prompt.version(),
                                sceneConfig.getTimeoutMs()), List.of());
                response = result.response();
                provider = result.provider();
                model = result.model();
            }
            long durationMs = elapsedMillis(startedAt);
            if (response == null || response.getResult() == null
                    || response.getResult().getOutput() == null) {
                invocationLogService.recordFailure(userId, scene.getCode(), provider, model,
                        prompt.version(), AiErrorCode.MODEL_UNAVAILABLE.code(), durationMs);
                metrics.chatFailure(scene.getCode(), provider, model,
                        AiErrorCode.MODEL_UNAVAILABLE.code(), durationMs);
                throw new BusinessException(AiErrorCode.MODEL_UNAVAILABLE);
            }

            AiTokenUsage usage = extractUsage(response);
            quotaService.settle(reservation, usage.totalTokens());
            settled = true;

            ParsedDraft parsed = parseDraft(response.getResult().getOutput().getText(), allowed.keySet());
            if (parsed == null || parsed.draftReply().isBlank()) {
                invocationLogService.recordFailure(userId, scene.getCode(), provider, model,
                        prompt.version(), AiErrorCode.TICKET_DRAFT_PARSE_FAILED.code(), durationMs);
                metrics.chatFailure(scene.getCode(), provider, model,
                        AiErrorCode.TICKET_DRAFT_PARSE_FAILED.code(), durationMs);
                throw new BusinessException(AiErrorCode.TICKET_DRAFT_PARSE_FAILED);
            }

            Long invocationId = invocationLogService.recordSuccess(userId, scene.getCode(),
                    provider, model, prompt.version(), usage, durationMs);
            metrics.chatSuccess(scene.getCode(), provider, model, usage, durationMs);
            log.info("工单 AI 草稿生成成功，operatorId={}，ticketType={}，promptVersion={}，totalTokens={}，durationMs={}",
                    userId, normalizedType, prompt.version(), usage.totalTokens(), durationMs);
            return new AiTicketDraftResponse(parsed.suggestedCategory(), parsed.draftReply(),
                    prompt.version(), model, invocationId);
        } catch (RuntimeException exception) {
            if (!settled) {
                quotaService.release(reservation);
            }
            throw exception;
        }
    }

    /**
     * 校验并解析模型草稿 JSON：分类编码必须在白名单内，正文非空且限长 1000 字。
     */
    private ParsedDraft parseDraft(String text, java.util.Set<String> allowedCodes) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String json = extractJsonObject(text);
        if (json == null) {
            return null;
        }
        Map<String, Object> raw;
        try {
            raw = JSON.readValue(json, new TypeReference<Map<String, Object>>() { });
        } catch (RuntimeException exception) {
            return null;
        }
        if (raw == null || !(raw.get("draftReply") instanceof String reply)) {
            return null;
        }
        String cleanReply = TicketTextSanitizer.truncateCodePoints(
                reply.replaceAll("(?i)<\\s*/?\\s*user_input\\s*>", " ").strip(),
                MAX_DRAFT_REPLY_CHARS);
        if (cleanReply.isEmpty()) {
            return null;
        }
        String suggested = null;
        if (raw.get("categoryCode") instanceof String code) {
            String candidate = code.trim();
            // 模型猜测词表外编码时只丢弃分类建议，仍保留可用回复草稿。
            if (allowedCodes.contains(candidate)) {
                suggested = candidate;
            }
        }
        return new ParsedDraft(suggested, cleanReply);
    }

    /** 拼接可选分类说明文本，并标出当前分类供模型参考。 */
    private String buildCategoryOptionsText(Map<String, String> allowed, String currentCategory) {
        String current = currentCategory == null ? "" : currentCategory.trim();
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : allowed.entrySet()) {
            sb.append("- ").append(entry.getKey()).append("：").append(entry.getValue());
            if (entry.getKey().equals(current)) {
                sb.append("（当前工单已选）");
            }
            sb.append('\n');
        }
        return sb.toString().stripTrailing();
    }

    /** 拼接相似参考文本；所有片段再次脱敏并限长，避免放大输入 token。 */
    private String buildSimilarReferencesText(List<AiTicketDraftRequest.SimilarReference> references) {
        if (references == null || references.isEmpty()) {
            return "（暂无已索引的相似历史工单）";
        }
        StringBuilder sb = new StringBuilder();
        int index = 1;
        for (AiTicketDraftRequest.SimilarReference ref : references) {
            if (ref == null || ref.problemText() == null || ref.problemText().isBlank()) {
                continue;
            }
            String categoryLabel = TicketTextSanitizer.sanitizeBounded(ref.categoryLabel(), 40);
            String problem = TicketTextSanitizer.sanitizeBounded(ref.problemText(), 400);
            String reply = TicketTextSanitizer.sanitizeBounded(ref.staffReply(), 300);
            sb.append("[参考").append(index++).append("] 分类：").append(categoryLabel)
                    .append("；问题：").append(problem)
                    .append("；历史公开回复参考：").append(reply.isEmpty() ? "暂无" : reply)
                    .append('\n');
            if (index > 10) {
                break;
            }
        }
        return index == 1 ? "（暂无已索引的相似历史工单）" : sb.toString().stripTrailing();
    }

    /** 截取第一个括号配对完整的 JSON 对象（忽略字符串字面量内的花括号）。 */
    private String extractJsonObject(String text) {
        int start = text.indexOf('{');
        if (start < 0) {
            return null;
        }
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return text.substring(start, i + 1);
                }
            }
        }
        return null;
    }

    private boolean isUpToDate(AiVectorDocumentDO row, String hash, String model, int dimension) {
        return row != null
                && hash.equals(row.getContentHash())
                && model.equals(row.getEmbeddingModel())
                && Integer.valueOf(dimension).equals(row.getEmbeddingDimension())
                && SCHEMA_VERSION.equals(row.getSchemaVersion());
    }

    private void requireEnabled() {
        if (!properties.isEnabled()) {
            throw new BusinessException(AiErrorCode.VECTOR_UNAVAILABLE, "工单 AI 向量功能未启用");
        }
    }

    private TicketStore requireStore() {
        TicketStore store = stores.getIfAvailable();
        if (store == null) {
            throw new BusinessException(AiErrorCode.VECTOR_UNAVAILABLE, "工单向量库未启用");
        }
        return store;
    }

    private String normalizeType(String type) {
        String normalized = type == null ? "" : type.trim().toUpperCase(java.util.Locale.ROOT);
        if (!"DINING".equals(normalized) && !"SOFTWARE".equals(normalized)) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "工单类型只支持 DINING 或 SOFTWARE");
        }
        return normalized;
    }

    private String normalizeTicketId(String ticketId) {
        String value = ticketId == null ? "" : ticketId.trim();
        if (!value.matches("[A-Za-z0-9-]{1,36}")) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "工单标识格式不合法");
        }
        return value;
    }

    private AiTokenUsage extractUsage(ChatResponse response) {
        if (response.getMetadata() == null || response.getMetadata().getUsage() == null) {
            return AiTokenUsage.ZERO;
        }
        Usage usage = response.getMetadata().getUsage();
        int input = Math.max(usage.getPromptTokens() == null ? 0 : usage.getPromptTokens(), 0);
        int output = Math.max(usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens(), 0);
        int total = Math.max(usage.getTotalTokens() == null ? 0 : usage.getTotalTokens(), 0);
        return new AiTokenUsage(input, output, Math.max(total, input + output));
    }

    private String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("无法计算 SHA-256", exception);
        }
    }

    private long elapsedMillis(long startedAt) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt));
    }

    /** 草稿解析中间结果。 */
    private record ParsedDraft(String suggestedCategory, String draftReply) {
    }
}
