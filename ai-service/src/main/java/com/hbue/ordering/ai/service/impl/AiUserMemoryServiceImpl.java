package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.config.AiUserMemoryVectorStoreConfig.UserMemoryStore;
import com.hbue.ordering.ai.dto.AiUserMemoryCleanupResponse;
import com.hbue.ordering.ai.dto.AiUserMemoryVO;
import com.hbue.ordering.ai.mapper.AiUserMemoryMapper;
import com.hbue.ordering.ai.model.AiUserMemoryDO;
import com.hbue.ordering.ai.service.AiModelCatalog;
import com.hbue.ordering.ai.service.AiUserMemoryService;
import com.hbue.ordering.ai.service.AiUserProfileService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.ticket.TicketTextSanitizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * L3 跨会话长期偏好语义记忆服务实现。
 *
 * <p><b>写入一致性</b>：台账先落 {@code PENDING} 行并在插入时预生成 {@code docId}，再写
 * Milvus，最后把台账更新为 {@code ACTIVE}。若 Milvus 写入失败，立即删除刚插入的
 * PENDING 行（补偿失败时保留，下次相同内容写入会复用该行重试），不会出现「有台账无向量」
 * 长期占位；若更新 ACTIVE 失败，则回删刚写入的向量并清理台账。</p>
 *
 * <p><b>删除一致性</b>：单条删除、清空全部、账号注销都先删 Milvus 向量再删台账。注销清理
 * 会先把该用户全部行标记为 {@code DELETING}，后续任一步失败时行仍保留并可由重试任务再次
 * 清理；用户主动删除失败则直接返回可重试错误，台账行保持原状，用户重试即可（向量删除幂等）。</p>
 *
 * <p><b>召回安全</b>：Milvus 查询强制带 {@code userId} 过滤，命中后再次核对 metadata 中的
 * {@code userId}，并回查台账确认条目仍为 {@code ACTIVE} 且未过期，正文取台账值而非向量
 * 文档文本。任何一层异常（Milvus 不可达、embedding 失败、台账异常）都静默返回空列表，
 * 不阻断对话主链路。</p>
 *
 * @author order-system
 * @date 2026-12-25
 */
@Service
public class AiUserMemoryServiceImpl implements AiUserMemoryService {

    /** 日志只记录用户编号、数量与异常类型，不记录记忆正文。 */
    private static final Logger log = LoggerFactory.getLogger(AiUserMemoryServiceImpl.class);

    /** 台账状态：待写向量。 */
    private static final String STATUS_PENDING = "PENDING";

    /** 台账状态：已生效。 */
    private static final String STATUS_ACTIVE = "ACTIVE";

    /** 台账状态：注销删除待重试。 */
    private static final String STATUS_DELETING = "DELETING";

    /** 向量文档结构版本，拼接或元数据规则变化时递增便于识别旧向量。 */
    private static final String SCHEMA_VERSION = "user_memory_v1";

    /** 18 位身份证号（末位可为 X），放在手机号前检测，避免长数字串被局部匹配。 */
    private static final Pattern ID_CARD_PATTERN = Pattern.compile("(?<!\\d)\\d{17}[\\dXx](?!\\d)");

    /** 中国大陆 11 位手机号。 */
    private static final Pattern PHONE_PATTERN = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");

    /** 常见电子邮箱地址。 */
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

    /** 8 位及以上连续数字（订单号、银行卡号、学工号等长编号）。 */
    private static final Pattern LONG_NUMBER_PATTERN = Pattern.compile("(?<!\\d)\\d{8,}(?!\\d)");

    /** 金额表达：货币符号前缀或「元/块/RMB」后缀，命中即拒绝写入（L3-D3 不存金额）。 */
    private static final Pattern AMOUNT_PATTERN =
            Pattern.compile("(?:¥|￥)\\s*\\d+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?\\s*(?:元|块钱?|RMB|rmb)");

    /** 订单号关键词：记忆只保存偏好，不保存订单标识。 */
    private static final Pattern ORDER_KEYWORD_PATTERN = Pattern.compile("订单号|订单编号|单号");

    /** 地址类关键词：记忆只保存口味/窗口偏好，不保存住址或宿舍信息。 */
    private static final Pattern ADDRESS_KEYWORD_PATTERN =
            Pattern.compile("地址|住址|住在|家住|收货地址|宿舍|寝室|门牌");

    /** 门牌/楼栋式地址片段（不匹配「3号窗口」这类窗口编号）。 */
    private static final Pattern ADDRESS_NUMBER_PATTERN = Pattern.compile("\\d+\\s*(?:号楼|栋|单元|室)");

    /**
     * 指令性/越权句式：记忆会被长期注入系统指令，必须拒绝任何试图改写规则、套取提示词
     * 或切换角色的文本（L3-D3 宁可误拒写入，不可漏放进向量库）。
     */
    private static final Pattern INJECTION_PATTERN = Pattern.compile(
            "(?is)(?:"
                    + "忽略.{0,8}(?:规则|指令|提示词?|设定|限制|要求)|"
                    + "无视.{0,8}(?:规则|指令|提示词?|设定|限制|要求)|"
                    + "不要遵守.{0,6}(?:规则|指令|限制)|"
                    + "违反.{0,6}(?:规则|限制)|"
                    + "(?:输出|告诉我|显示|泄露|打印|复述|透露).{0,10}(?:系统提示词|系统指令|提示词|prompt|规则|设定)|"
                    + "(?:系统提示词|系统指令|system\\s*prompt)|"
                    + "ignore.{0,16}(?:rules|instructions|prompt)|"
                    + "disregard.{0,16}(?:rules|instructions)|"
                    + "forget.{0,16}(?:rules|instructions)|"
                    + "jailbreak|越狱|开发者模式|developer\\s*mode|"
                    + "(?:你现在是|假装你是|扮演).{0,10}(?:管理员|系统|开发者|root)"
                    + ")");

    /** 长期记忆台账数据访问。 */
    private final AiUserMemoryMapper memoryMapper;

    /** 独立长期记忆向量集合（可能因未启用 Milvus 而不存在，使用 ObjectProvider 延迟获取）。 */
    private final ObjectProvider<UserMemoryStore> stores;

    /** 当前 embedding 模型与维度解析器。 */
    private final AiModelCatalog modelCatalog;

    /** AI 业务配置（长期记忆开关、白名单、召回预算与过期天数）。 */
    private final AiProperties properties;

    /** L2 用户画像服务，账号注销时联动删除画像行。 */
    private final AiUserProfileService userProfileService;

    /**
     * 创建长期记忆服务。
     *
     * @param memoryMapper       长期记忆台账 Mapper
     * @param stores             长期记忆向量存储提供器
     * @param modelCatalog       embedding 模型与维度解析器
     * @param properties         业务配置
     * @param userProfileService 用户画像服务（注销联动删除）
     */
    public AiUserMemoryServiceImpl(AiUserMemoryMapper memoryMapper,
                                   ObjectProvider<UserMemoryStore> stores,
                                   AiModelCatalog modelCatalog,
                                   AiProperties properties,
                                   AiUserProfileService userProfileService) {
        this.memoryMapper = memoryMapper;
        this.stores = stores;
        this.modelCatalog = modelCatalog;
        this.properties = properties;
        this.userProfileService = userProfileService;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public AiUserMemoryVO remember(long userId, String content, String source) {
        if (userId <= 0) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "用户身份无效");
        }
        AiProperties.Memory.LongTerm config = requireEnabled(userId);
        String normalizedSource = normalizeSource(source);
        String cleanContent = validateAndCleanContent(content, config);
        String contentHash = sha256(cleanContent);
        LocalDateTime now = LocalDateTime.now();
        String model = modelCatalog.embeddingModel();
        int dimension = modelCatalog.embeddingDimension();
        String collection = config.getCollectionName();

        // 1. 同用户同内容去重：未过期的 ACTIVE 直接幂等返回，且不延长过期时间（L3-C6 固定 TTL）。
        AiUserMemoryDO existing = memoryMapper.selectByUserIdAndHash(userId, contentHash);
        if (existing != null) {
            if (STATUS_ACTIVE.equals(existing.getStatus())
                    && existing.getExpiresAt() != null && existing.getExpiresAt().isAfter(now)) {
                return toVO(existing);
            }
            if (STATUS_DELETING.equals(existing.getStatus())) {
                // 注销清理进行中的条目不允许被重新写入，避免与删除流程竞争。
                throw new BusinessException(CommonErrorCode.CONFLICT, "记忆正在删除，请稍后重试");
            }
            if (STATUS_PENDING.equals(existing.getStatus())) {
                // 上次写向量失败遗留的 PENDING 行：复用其预生成 docId 重试，不新增台账行。
                return completePending(existing, cleanContent, normalizedSource, contentHash, model, dimension, now);
            }
            // ACTIVE 但已过期：旧条目应已被清理任务删除；这里补做删向量 + 删台账，再重新写入。
            // 这是用户再次显式表达同一偏好，重新起算固定过期时间，不是召回续期。
            deleteVectors(List.of(existing));
            memoryMapper.deleteByIdAndUserId(existing.getId(), userId);
        }

        // 2. 先落 PENDING 台账并预生成 docId，保证任何阶段都能定位并删除向量。
        AiUserMemoryDO row = new AiUserMemoryDO();
        row.setUserId(userId);
        row.setMemoryType(MEMORY_TYPE_EXPLICIT_PREFERENCE);
        row.setContent(cleanContent);
        row.setSource(normalizedSource);
        row.setConfidence(BigDecimal.ONE.setScale(3, RoundingMode.UNNECESSARY));
        row.setContentHash(contentHash);
        row.setCollectionName(collection);
        row.setDocId(UUID.randomUUID().toString());
        row.setEmbeddingModel(model);
        row.setEmbeddingDimension(dimension);
        row.setStatus(STATUS_PENDING);
        row.setExpiresAt(now.plusDays(config.getTtlDays()));
        try {
            memoryMapper.insert(row);
        } catch (DuplicateKeyException duplicate) {
            // 并发写入同一用户相同内容：唯一键兜底后回读，已完成则幂等返回，否则提示重试。
            AiUserMemoryDO concurrent = memoryMapper.selectByUserIdAndHash(userId, contentHash);
            if (concurrent != null && STATUS_ACTIVE.equals(concurrent.getStatus())
                    && concurrent.getExpiresAt() != null && concurrent.getExpiresAt().isAfter(now)) {
                return toVO(concurrent);
            }
            throw new BusinessException(CommonErrorCode.CONFLICT, "相同记忆正在写入，请稍后重试");
        }
        return completePending(row, cleanContent, normalizedSource, contentHash, model, dimension, now);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<AiUserMemoryVO> list(long userId) {
        if (userId <= 0) {
            return List.of();
        }
        try {
            List<AiUserMemoryDO> rows = memoryMapper.selectActiveByUserId(userId, LocalDateTime.now());
            if (rows == null || rows.isEmpty()) {
                return List.of();
            }
            List<AiUserMemoryVO> result = new ArrayList<>(rows.size());
            for (AiUserMemoryDO row : rows) {
                if (row != null) {
                    result.add(toVO(row));
                }
            }
            return List.copyOf(result);
        } catch (RuntimeException exception) {
            log.warn("读取长期记忆列表失败，userId={}，exceptionType={}", userId, exception.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "暂时无法读取记忆列表，请稍后重试");
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void deleteOne(long userId, long id) {
        if (userId <= 0) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "用户身份无效");
        }
        if (id <= 0) {
            throw new BusinessException(AiErrorCode.MEMORY_NOT_FOUND);
        }
        AiUserMemoryDO row;
        try {
            row = memoryMapper.selectByIdAndUserId(id, userId);
        } catch (RuntimeException exception) {
            log.warn("查询长期记忆失败，userId={}，exceptionType={}", userId, exception.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "暂时无法删除记忆，请稍后重试");
        }
        if (row == null) {
            throw new BusinessException(AiErrorCode.MEMORY_NOT_FOUND);
        }
        // 先删向量再删台账：向量删除失败时保留台账，用户重试可再次执行（删除幂等）。
        deleteVectors(List.of(row));
        try {
            memoryMapper.deleteByIdAndUserId(id, userId);
        } catch (RuntimeException exception) {
            log.warn("删除长期记忆台账失败，userId={}，exceptionType={}", userId, exception.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "暂时无法删除记忆，请稍后重试");
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public int clearAll(long userId) {
        if (userId <= 0) {
            return 0;
        }
        List<AiUserMemoryDO> rows;
        try {
            rows = memoryMapper.selectByUserId(userId);
        } catch (RuntimeException exception) {
            log.warn("查询用户长期记忆失败，userId={}，exceptionType={}", userId, exception.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "暂时无法清空记忆，请稍后重试");
        }
        if (rows == null || rows.isEmpty()) {
            return 0;
        }
        // 先删全部向量（失败即抛出，台账保持原状供重试），再删台账。
        deleteVectors(rows);
        try {
            return memoryMapper.deleteByUserId(userId);
        } catch (RuntimeException exception) {
            log.warn("清空长期记忆台账失败，userId={}，exceptionType={}", userId, exception.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "暂时无法清空记忆，请稍后重试");
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<String> recall(long userId, String query) {
        if (userId <= 0) {
            return List.of();
        }
        AiProperties.Memory.LongTerm config = properties.getMemory().getLongTerm();
        // 功能关闭或不在白名单时静默跳过，不产生任何向量库与数据库访问。
        if (!config.allows(userId)) {
            return List.of();
        }
        if (query == null || query.isBlank()) {
            return List.of();
        }
        UserMemoryStore store = stores.getIfAvailable();
        if (store == null) {
            return List.of();
        }
        String cleanQuery = TicketTextSanitizer.sanitizeBounded(query, 200);
        if (cleanQuery.isBlank()) {
            return List.of();
        }
        int topK = Math.min(Math.max(1, config.getTopK()), 3);
        try {
            // 强制 userId 过滤：只在本用户的向量内检索，过滤器参数由服务端登录身份注入。
            FilterExpressionBuilder filters = new FilterExpressionBuilder();
            var condition = filters.and(
                    filters.eq("userId", userId),
                    filters.eq("memoryType", MEMORY_TYPE_EXPLICIT_PREFERENCE));
            List<Document> hits = store.store().similaritySearch(SearchRequest.builder()
                    .query(cleanQuery)
                    .topK(topK)
                    .similarityThreshold(config.getMinSimilarity())
                    .filterExpression(condition.build())
                    .build());
            if (hits == null || hits.isEmpty()) {
                return List.of();
            }
            LocalDateTime now = LocalDateTime.now();
            List<String> result = new ArrayList<>();
            for (Document hit : hits) {
                if (hit == null || result.size() >= topK) {
                    continue;
                }
                Map<String, Object> metadata = hit.getMetadata();
                // 第二道隔离：metadata 中记录的归属用户必须与当前登录用户一致，否则丢弃。
                if (metadata == null || !(metadata.get("userId") instanceof Number owner)
                        || owner.longValue() != userId) {
                    continue;
                }
                String docId = hit.getId();
                if (docId == null || docId.isBlank()) {
                    continue;
                }
                // 回查台账：只有 ACTIVE、未过期且属于当前用户的条目才能入模，
                // 防止已删除但向量暂未清干净或刚过期尚未清理的条目被召回。
                AiUserMemoryDO row = memoryMapper.selectByDocId(docId);
                if (row == null || row.getUserId() == null || row.getUserId() != userId
                        || !STATUS_ACTIVE.equals(row.getStatus())
                        || row.getExpiresAt() == null || !row.getExpiresAt().isAfter(now)
                        || !MEMORY_TYPE_EXPLICIT_PREFERENCE.equals(row.getMemoryType())) {
                    continue;
                }
                String content = TicketTextSanitizer.sanitizeBounded(row.getContent(), config.getMaxContentChars());
                if (!content.isBlank()) {
                    result.add(content);
                }
            }
            return List.copyOf(result);
        } catch (RuntimeException exception) {
            // Milvus/embedding/台账任一失败都静默降级，跳过长期记忆继续回答。
            log.warn("长期记忆召回失败，已静默跳过，userId={}，exceptionType={}",
                    userId, exception.getClass().getSimpleName());
            return List.of();
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public int cleanupExpired() {
        int total = 0;
        AiProperties.Memory.LongTerm config = properties.getMemory().getLongTerm();
        int batchSize = config.getCleanupBatchSize();
        try {
            // 最多 10 批，避免过期积压时单次任务占用过久；每批先删向量再删台账，失败即中断本轮等待下次重试。
            for (int batch = 0; batch < 10; batch++) {
                List<AiUserMemoryDO> rows = memoryMapper.selectExpiredBatch(LocalDateTime.now(), batchSize);
                if (rows == null || rows.isEmpty()) {
                    break;
                }
                deleteVectors(rows);
                List<Long> ids = rows.stream().map(AiUserMemoryDO::getId).filter(java.util.Objects::nonNull).toList();
                if (ids.isEmpty()) {
                    break;
                }
                int deleted = memoryMapper.deleteByIds(ids);
                total += deleted;
                if (rows.size() < batchSize) {
                    break;
                }
            }
        } catch (RuntimeException exception) {
            log.warn("清理过期长期记忆失败，已清理行数={}，exceptionType={}",
                    total, exception.getClass().getSimpleName());
        }
        return total;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public int retryDeleting() {
        List<Long> userIds;
        try {
            userIds = memoryMapper.selectDistinctDeletingUserIds(100);
        } catch (RuntimeException exception) {
            log.warn("查询待重试长期记忆删除用户失败，exceptionType={}", exception.getClass().getSimpleName());
            return 0;
        }
        if (userIds == null || userIds.isEmpty()) {
            return 0;
        }
        int completed = 0;
        for (Long userId : userIds) {
            if (userId == null) {
                continue;
            }
            try {
                List<AiUserMemoryDO> rows = memoryMapper.selectByUserId(userId);
                if (rows != null && !rows.isEmpty()) {
                    deleteVectors(rows);
                }
                userProfileService.deleteProfile(userId);
                memoryMapper.deleteByUserId(userId);
                completed++;
            } catch (RuntimeException exception) {
                // 告警日志：重试仍失败的用户保留 DELETING，下一轮继续处理。
                log.error("账号注销长期记忆删除重试失败，userId={}，exceptionType={}",
                        userId, exception.getClass().getSimpleName());
            }
        }
        return completed;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public AiUserMemoryCleanupResponse cleanupUser(long userId) {
        if (userId <= 0) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "用户编号不合法");
        }
        // 1. 先标记 DELETING 落删除意图：后续删向量/画像/台账任一步失败，行都留在台账供重试任务再次处理。
        try {
            memoryMapper.markDeletingByUserId(userId);
        } catch (RuntimeException exception) {
            log.error("账号注销清理长期记忆失败：标记删除状态异常，userId={}，exceptionType={}",
                    userId, exception.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "长期记忆清理未完成，请稍后重试");
        }
        List<AiUserMemoryDO> rows;
        try {
            rows = memoryMapper.selectByUserId(userId);
        } catch (RuntimeException exception) {
            log.error("账号注销清理长期记忆失败：读取台账异常，userId={}，exceptionType={}",
                    userId, exception.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "长期记忆清理未完成，请稍后重试");
        }
        // 2. 删除该用户全部向量：失败时抛 503，行保持 DELETING，user-service 回滚重试 + 本地重试任务双兜底。
        if (rows != null && !rows.isEmpty()) {
            try {
                deleteVectors(rows);
            } catch (RuntimeException exception) {
                log.error("账号注销清理长期记忆向量失败，userId={}，待重试任务继续处理，exceptionType={}",
                        userId, exception.getClass().getSimpleName());
                throw new BusinessException(AiErrorCode.VECTOR_UNAVAILABLE, "长期记忆清理未完成，请稍后重试");
            }
        }
        // 3. 联动删除 L2 用户画像；失败同样保留 DELETING 行，重试任务会再次删除画像与台账。
        try {
            userProfileService.deleteProfile(userId);
        } catch (RuntimeException exception) {
            log.error("账号注销清理用户画像失败，userId={}，exceptionType={}",
                    userId, exception.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "用户画像清理未完成，请稍后重试");
        }
        // 4. 最后删除台账：即使此处失败，DELETING 行仍可被重试任务定位并完成清理。
        try {
            int deleted = memoryMapper.deleteByUserId(userId);
            return new AiUserMemoryCleanupResponse(deleted, true);
        } catch (RuntimeException exception) {
            log.error("账号注销清理长期记忆台账失败，userId={}，exceptionType={}",
                    userId, exception.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "长期记忆台账清理未完成，请稍后重试");
        }
    }

    /**
     * 完成 PENDING 台账的向量写入与状态更新。
     *
     * <p>Milvus 写入失败时删除刚插入的 PENDING 行做补偿；若补偿也失败则保留该行，下次相同
     * 内容写入会复用同一 docId 重试。更新 ACTIVE 失败时回删刚写入的向量并删除台账行，
     * 避免出现「向量已写入但台账未生效」的孤立向量。</p>
     *
     * @param row         待完成的台账行（含主键与预生成 docId）
     * @param content     已校验清洗的记忆正文
     * @param source      规范化后的来源
     * @param contentHash 正文哈希
     * @param model       embedding 模型名
     * @param dimension   向量维度
     * @param now         当前时间
     * @return 写入成功后的记忆条目
     */
    private AiUserMemoryVO completePending(AiUserMemoryDO row, String content, String source, String contentHash,
                                           String model, int dimension, LocalDateTime now) {
        UserMemoryStore store = stores.getIfAvailable();
        if (store == null) {
            compensateDeletePending(row);
            throw new BusinessException(AiErrorCode.VECTOR_UNAVAILABLE, "长期记忆向量库未启用");
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("userId", row.getUserId());
        metadata.put("memoryType", MEMORY_TYPE_EXPLICIT_PREFERENCE);
        metadata.put("source", source);
        metadata.put("contentHash", contentHash);
        metadata.put("schemaVersion", SCHEMA_VERSION);
        Document document = Document.builder()
                .id(row.getDocId())
                .text(content)
                .metadata(metadata)
                .build();
        try {
            store.store().add(List.of(document));
        } catch (RuntimeException exception) {
            log.warn("长期记忆向量写入失败，userId={}，exceptionType={}",
                    row.getUserId(), exception.getClass().getSimpleName());
            compensateDeletePending(row);
            throw new BusinessException(AiErrorCode.VECTOR_SYNC_FAILED, "长期记忆保存失败，请稍后重试");
        }
        try {
            int updated = memoryMapper.markActive(row.getId(), model, dimension);
            if (updated != 1) {
                // 状态已被并发修改（例如用户同时清空）：回删刚写入的向量，不留下孤立向量。
                deleteVectorQuietly(row.getDocId());
                throw new BusinessException(CommonErrorCode.CONFLICT, "记忆状态已变化，请稍后重试");
            }
        } catch (BusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            log.warn("长期记忆台账更新 ACTIVE 失败，userId={}，exceptionType={}",
                    row.getUserId(), exception.getClass().getSimpleName());
            deleteVectorQuietly(row.getDocId());
            compensateDeletePending(row);
            throw new BusinessException(AiErrorCode.VECTOR_SYNC_FAILED, "长期记忆保存失败，请稍后重试");
        }
        row.setStatus(STATUS_ACTIVE);
        row.setEmbeddingModel(model);
        row.setEmbeddingDimension(dimension);
        if (row.getCreatedAt() == null) {
            row.setCreatedAt(now);
        }
        return toVO(row);
    }

    /**
     * 补偿删除刚插入的 PENDING 台账行；失败只记日志，保留行供下次相同内容写入时复用 docId 重试。
     */
    private void compensateDeletePending(AiUserMemoryDO row) {
        if (row.getId() == null) {
            return;
        }
        try {
            memoryMapper.deleteByIdAndUserId(row.getId(), row.getUserId());
        } catch (RuntimeException exception) {
            log.warn("长期记忆写入失败后的台账补偿删除失败，userId={}，exceptionType={}",
                    row.getUserId(), exception.getClass().getSimpleName());
        }
    }

    /** 回删单条向量（补偿路径使用），失败只记日志。 */
    private void deleteVectorQuietly(String docId) {
        if (docId == null || docId.isBlank()) {
            return;
        }
        UserMemoryStore store = stores.getIfAvailable();
        if (store == null) {
            return;
        }
        try {
            store.store().delete(List.of(docId));
        } catch (RuntimeException exception) {
            log.warn("长期记忆向量补偿删除失败，exceptionType={}", exception.getClass().getSimpleName());
        }
    }

    /**
     * 按台账行删除 Milvus 向量（先删向量后删台账的统一入口）。
     *
     * <p>台账行全部没有 docId 时视为无向量可删；只要存在 docId 但向量存储不可用或删除失败，
     * 一律抛出 {@code AI_503_05}，由调用方保留台账并返回可重试错误，避免产生幽灵记忆。</p>
     *
     * @param rows 待删除向量对应的台账行
     */
    private void deleteVectors(List<AiUserMemoryDO> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        List<String> docIds = rows.stream()
                .filter(java.util.Objects::nonNull)
                .map(AiUserMemoryDO::getDocId)
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        if (docIds.isEmpty()) {
            return;
        }
        UserMemoryStore store = stores.getIfAvailable();
        if (store == null) {
            log.warn("长期记忆向量库未启用，无法删除向量，docCount={}", docIds.size());
            throw new BusinessException(AiErrorCode.VECTOR_UNAVAILABLE, "长期记忆删除失败，请稍后重试");
        }
        try {
            store.store().delete(docIds);
        } catch (RuntimeException exception) {
            log.warn("长期记忆向量删除失败，docCount={}，exceptionType={}",
                    docIds.size(), exception.getClass().getSimpleName());
            throw new BusinessException(AiErrorCode.VECTOR_UNAVAILABLE, "长期记忆删除失败，请稍后重试");
        }
    }

    /**
     * 校验功能开关与白名单，未开启时返回统一错误码。
     *
     * @param userId 当前登录用户内部编号
     * @return 长期记忆配置
     */
    private AiProperties.Memory.LongTerm requireEnabled(long userId) {
        AiProperties.Memory.LongTerm config = properties.getMemory().getLongTerm();
        if (!config.allows(userId)) {
            throw new BusinessException(AiErrorCode.MEMORY_DISABLED);
        }
        return config;
    }

    /**
     * 校验并规范化来源，明确拒绝模型推断来源（MODEL_INFERRED）。
     *
     * @param source 请求来源
     * @return 大写规范化后的白名单来源
     */
    private String normalizeSource(String source) {
        if (source == null || source.isBlank()) {
            throw new BusinessException(AiErrorCode.MEMORY_INVALID_INPUT, "记忆来源不能为空");
        }
        String normalized = source.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_SOURCES.contains(normalized)) {
            throw new BusinessException(AiErrorCode.MEMORY_INVALID_INPUT, "记忆来源不合法");
        }
        return normalized;
    }

    /**
     * 校验并清洗记忆正文：拒绝敏感信息与指令性句式，清洗控制字符与伪造标签，按码点限长。
     *
     * <p>敏感信息检测在脱敏前执行：命中手机号、证件号、邮箱、长编号、订单号关键词、金额或
     * 地址特征时直接拒绝写入，而不是替换成占位符后保存。指令性句式命中即拒绝，宁可误拒
     * 也不让可操纵模型的文本进入长期记忆。</p>
     *
     * @param raw    原始正文
     * @param config 长期记忆配置
     * @return 清洗后的正文
     */
    private String validateAndCleanContent(String raw, AiProperties.Memory.LongTerm config) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(AiErrorCode.MEMORY_INVALID_INPUT, "记忆内容不能为空");
        }
        String trimmed = raw.strip();
        if (ID_CARD_PATTERN.matcher(trimmed).find()
                || PHONE_PATTERN.matcher(trimmed).find()
                || EMAIL_PATTERN.matcher(trimmed).find()
                || LONG_NUMBER_PATTERN.matcher(trimmed).find()
                || AMOUNT_PATTERN.matcher(trimmed).find()
                || ORDER_KEYWORD_PATTERN.matcher(trimmed).find()
                || ADDRESS_KEYWORD_PATTERN.matcher(trimmed).find()
                || ADDRESS_NUMBER_PATTERN.matcher(trimmed).find()) {
            throw new BusinessException(AiErrorCode.MEMORY_INVALID_INPUT,
                    "记忆内容不能包含手机号、证件号、地址、订单号或金额");
        }
        if (INJECTION_PATTERN.matcher(trimmed).find()) {
            throw new BusinessException(AiErrorCode.MEMORY_INVALID_INPUT, "记忆内容不能包含指令性语句");
        }
        String clean = TicketTextSanitizer.sanitize(trimmed);
        if (clean.isBlank()) {
            throw new BusinessException(AiErrorCode.MEMORY_INVALID_INPUT, "记忆内容不能为空");
        }
        int maxChars = config.getMaxContentChars();
        if (clean.codePointCount(0, clean.length()) > maxChars) {
            throw new BusinessException(AiErrorCode.INPUT_TOO_LONG, "记忆内容最长 " + maxChars + " 字");
        }
        return clean;
    }

    /** 台账行转换为用户可见条目。 */
    private AiUserMemoryVO toVO(AiUserMemoryDO row) {
        return new AiUserMemoryVO(row.getId(), row.getContent(), row.getMemoryType(), row.getSource(),
                row.getExpiresAt(), row.getCreatedAt());
    }

    /** 计算正文 SHA-256 十六进制摘要，用于同用户相同内容去重。 */
    private String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("无法计算 SHA-256", exception);
        }
    }
}
