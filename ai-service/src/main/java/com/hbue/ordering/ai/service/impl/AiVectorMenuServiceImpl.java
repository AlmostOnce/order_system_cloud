package com.hbue.ordering.ai.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.dto.AiVectorSearchHit;
import com.hbue.ordering.ai.dto.AiVectorSearchRequest;
import com.hbue.ordering.ai.dto.AiVectorSearchResponse;
import com.hbue.ordering.ai.dto.AiVectorSyncResponse;
import com.hbue.ordering.ai.dto.AiVectorTestCleanupResponse;
import com.hbue.ordering.ai.dto.AiVectorTestIngestRequest;
import com.hbue.ordering.ai.dto.AiVectorTestIngestResponse;
import com.hbue.ordering.ai.dto.AiVectorTestSearchHit;
import com.hbue.ordering.ai.dto.AiVectorTestSearchRequest;
import com.hbue.ordering.ai.dto.AiVectorTestSearchResponse;
import com.hbue.ordering.ai.mapper.AiVectorDocumentMapper;
import com.hbue.ordering.ai.model.AiVectorDocumentDO;
import com.hbue.ordering.ai.service.AiModelCatalog;
import com.hbue.ordering.ai.service.AiVectorMenuService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.ScheduledTaskLock;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.dto.ProductSearchDocument;
import com.hbue.ordering.product.api.searchclient.ProductSearchSourceClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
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
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 菜单菜品向量同步与语义检索实现。
 *
 * <p><strong>同步流程</strong>：从 product-service 读取全部可检索窗口的菜品快照 → 与
 * {@code ai_vector_document} 登记表按 docId 比对 → 删除快照中已消失的旧向量与登记 →
 * 对新增/变更/强制重建的文档先删旧登记、再删旧向量、再分批调用 embedding 并写入
 * Milvus、最后写回登记。所有步骤都可重复执行：任何一步失败时，下一轮同步都会根据
 * 登记表状态补齐缺失项或重算未登记项。</p>
 *
 * <p><strong>为什么先删登记再删向量</strong>：若先删向量而登记仍保留旧哈希，写入新向量
 * 失败后下一轮会误判“已同步”而跳过，造成向量永久缺失；先让登记失效，失败后下一轮
 * 一定重试。反过来，删除已下架菜品时必须先删向量再删登记，否则登记消失后就再也
 * 找不到需要删除的 Milvus 主键。两种顺序的差异是本类幂等性的关键。</p>
 *
 * <p><strong>并发控制</strong>：手动同步与定时任务共用 Redis 分布式租约
 * {@code ScheduledTaskLock}，多实例同一时刻只有一个实例能进入同步；租约时长由
 * {@code ai.vector.menu.lock-lease-seconds} 控制，不自动续期，必须覆盖一次同步耗时。
 * 同步内部按批提交，批次之间不是数据库事务，依赖下一轮对账收敛。</p>
 *
 * <p><strong>检索</strong>：查询词由 Spring AI 的 embedding 模型转向量后在 Milvus 做
 * COSINE 相似度检索；过滤条件通过 {@link FilterExpressionBuilder} 生成表达式，始终
 * 附加 {@code sourceType == menu_product}，避免同一集合后续混入其它来源时串数据。
 * 命中结果只作候选召回：除菜品快照字段外，还返回来源类型与 {@code snapshotAt}
 * 快照时间，调用方可据此判断数据新鲜度，并在展示或下单前回查商品服务的实时状态。
 * Milvus 或 embedding 异常统一收敛为 {@link AiErrorCode#VECTOR_UNAVAILABLE}，具体
 * 异常只记录服务端日志，不向调用方暴露内部地址或堆栈。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Service
public class AiVectorMenuServiceImpl
        extends ServiceImpl<AiVectorDocumentMapper, AiVectorDocumentDO>
        implements AiVectorMenuService {

    /**
     * 日志对象。
     */
    private static final Logger log = LoggerFactory.getLogger(AiVectorMenuServiceImpl.class);

    /**
     * 向量来源类型：菜单菜品。写入文档 metadata 与登记表，并作为检索过滤条件。
     */
    public static final String SOURCE_TYPE_MENU_PRODUCT = "menu_product";

    /**
     * 向量来源类型：单条测试入库。与菜单检索过滤条件隔离，下一次菜单同步会按过期文档清理。
     */
    public static final String SOURCE_TYPE_TEST_INGEST = "test_ingest";

    /**
     * 向量化文本与 metadata 结构版本；文本拼接规则或字段含义变化时递增，促使全量重建。
     *
     * <p>2026-12-18 由 {@code v1} 升到 {@code v2}：metadata 新增 {@code snapshotAt}
     * 快照时间字段（P0-1 检索消费契约）。旧文档没有该字段，检索结果只能返回空
     * 快照时间，调用方无法判断新鲜度；升版本后下一次差量同步会把这些文档当作
     * 结构不一致全部重建，向量化文本本身未变，重建成本仅为一次 embedding。</p>
     */
    public static final String SCHEMA_VERSION = "v2";

    /**
     * 菜品向量文档主键前缀；最终 docId 形如 {@code menu:123}。
     */
    private static final String DOC_ID_PREFIX = "menu:";

    /**
     * 测试向量文档主键前缀；与 {@code menu:} 隔离，避免测试请求覆盖真实菜品向量。
     */
    private static final String TEST_DOC_ID_PREFIX = "t:";

    /**
     * 单条测试入库内容长度上限（按 Unicode 码点），与服务层校验保持一致。
     */
    private static final int TEST_CONTENT_MAX_CHARS = 2000;

    /**
     * 单条测试入库标题长度上限（按 Unicode 码点）。
     */
    private static final int TEST_TITLE_MAX_CHARS = 100;

    /**
     * Spring AI Milvus 集合主键列长度上限（VarChar(36)），组装 docId 时需显式校验。
     */
    private static final int MILVUS_DOC_ID_MAX_LENGTH = 36;

    /**
     * 同步分布式租约任务名；所有实例与手动接口必须使用同一个任务名才能互斥。
     */
    private static final String SYNC_LOCK_TASK = "ai-vector-menu-sync";

    /**
     * 元数据字段名常量，与检索过滤键、toHit 解析键保持一致，避免散落字符串拼写不一致。
     */
    private static final String META_SOURCE_TYPE = "sourceType";
    private static final String META_SOURCE_ID = "sourceId";
    private static final String META_CONTENT_HASH = "contentHash";
    private static final String META_SNAPSHOT_AT = "snapshotAt";
    private static final String META_EMBEDDING_MODEL = "embeddingModel";
    private static final String META_EMBEDDING_DIMENSION = "embeddingDimension";
    private static final String META_SCHEMA_VERSION = "schemaVersion";
    private static final String META_TITLE = "title";
    private static final String META_PRODUCT_ID = "productId";
    private static final String META_PRODUCT_NAME = "productName";
    private static final String META_DESCRIPTION = "description";
    private static final String META_CATEGORY_ID = "categoryId";
    private static final String META_CATEGORY_NAME = "categoryName";
    private static final String META_WINDOW_ID = "windowId";
    private static final String META_WINDOW_NAME = "windowName";
    private static final String META_RESTAURANT_ID = "restaurantId";
    private static final String META_RESTAURANT_NAME = "restaurantName";
    private static final String META_RESTAURANT_LOCATION = "restaurantLocation";
    private static final String META_PRICE = "price";
    private static final String META_IMAGE_URL = "imageUrl";
    private static final String META_SORT_ORDER = "sortOrder";

    /**
     * 只读商品快照客户端：只调用 product-service 的内部查询接口，不直接访问商品库。
     */
    private final ProductSearchSourceClient productSearchSourceClient;

    /**
     * 向量文档登记映射：记录每个已同步文档的哈希、模型、维度与结构版本。
     */
    private final AiVectorDocumentMapper vectorDocumentMapper;

    /**
     * 当前服务配置（向量同步批量、租约与检索默认阈值）；已通过启动校验。
     */
    private final AiProperties aiProperties;

    /**
     * 模型/集合配置解析器：读取当前生效的 embedding 模型名、集合名与维度。
     */
    private final AiModelCatalog modelCatalog;

    /**
     * 共享调度租约：基于 Redis SET NX EX，Redis 不可用时返回 null，不静默并行执行。
     */
    private final ScheduledTaskLock scheduledTaskLock;

    /**
     * VectorStore 延迟获取器。
     *
     * <p>使用 {@link ObjectProvider} 而非直接注入：当 {@code AI_VECTORSTORE_TYPE=none}
     * 时不装配 VectorStore Bean，直接构造注入会导致单轮对话服务无法启动。运行时
     * 若未装配，向量同步/检索返回 503，不影响测试或其它能力。</p>
     */
    private final ObjectProvider<VectorStore> vectorStoreProvider;

    /**
     * 服务间内部令牌，调用 product-service 内部接口时通过 X-Internal-Token 传递；
     * 为空时商品服务会拒绝请求，同步按失败处理。
     */
    private final String internalScopeToken;

    /**
     * 运行指标：向量检索调用量与耗时、同步结果与新鲜度。
     */
    private final AiMetrics metrics;

    /**
     * 创建菜单向量服务。
     *
     * @param productSearchSourceClient 商品快照客户端
     * @param vectorDocumentMapper      向量文档登记映射
     * @param aiProperties              AI 业务参数配置
     * @param modelCatalog              模型/集合配置解析器
     * @param scheduledTaskLock         共享调度租约
     * @param vectorStoreProvider       VectorStore 延迟获取器
     * @param internalScopeToken        服务间内部令牌
     * @param metrics                   运行指标
     */
    public AiVectorMenuServiceImpl(ProductSearchSourceClient productSearchSourceClient,
                                   AiVectorDocumentMapper vectorDocumentMapper,
                                   AiProperties aiProperties,
                                   AiModelCatalog modelCatalog,
                                   ScheduledTaskLock scheduledTaskLock,
                                   ObjectProvider<VectorStore> vectorStoreProvider,
                                   @Value("${internal.scope.token:}") String internalScopeToken,
                                   AiMetrics metrics) {
        this.productSearchSourceClient = productSearchSourceClient;
        this.vectorDocumentMapper = vectorDocumentMapper;
        this.aiProperties = aiProperties;
        this.modelCatalog = modelCatalog;
        this.scheduledTaskLock = scheduledTaskLock;
        this.vectorStoreProvider = vectorStoreProvider;
        this.internalScopeToken = internalScopeToken;
        this.metrics = metrics;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public AiVectorSyncResponse syncMenuVectors(boolean force) {
        ScheduledTaskLock.Lease lease = tryAcquireSyncLease();
        if (lease == null) {
            // 手动触发时明确告诉调用方稍后再试；不区分“别人正在同步”与“租约服务不可用”，
            // 两者都需要等待恢复，避免把 Redis 细节暴露给管理端。
            throw new BusinessException(CommonErrorCode.CONFLICT, "菜单向量同步正在执行，请稍后再试");
        }
        try (lease) {
            return executeSync(force);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Optional<AiVectorSyncResponse> syncMenuVectorsIfIdle(boolean force) {
        ScheduledTaskLock.Lease lease = tryAcquireSyncLease();
        if (lease == null) {
            return Optional.empty();
        }
        try (lease) {
            return Optional.of(executeSync(force));
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Optional<AiVectorSyncResponse> syncMenuWindowIfIdle(Long windowId) {
        if (windowId == null) {
            // 窗口 ID 是窗口级查询与删除的唯一条件，为空时无法定位范围，按参数错误拒绝。
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "档口 ID 不能为空");
        }
        ScheduledTaskLock.Lease lease = tryAcquireIncrementalLease();
        if (lease == null) {
            return Optional.empty();
        }
        try (lease) {
            return Optional.of(executeWindowSync(windowId));
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Optional<AiVectorSyncResponse> syncMenuProductIfIdle(Long windowId, Long productId) {
        if (windowId == null) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "档口 ID 不能为空");
        }
        if (productId == null) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "菜品 ID 不能为空");
        }
        ScheduledTaskLock.Lease lease = tryAcquireIncrementalLease();
        if (lease == null) {
            return Optional.empty();
        }
        try (lease) {
            return Optional.of(executeProductSync(windowId, productId));
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean isVectorStoreAvailable() {
        return vectorStoreProvider.getIfAvailable() != null;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public AiVectorTestIngestResponse ingestTestDocument(AiVectorTestIngestRequest request) {
        long startedNanos = System.nanoTime();
        // 服务层再次校验关键边界：Bean Validation 可能被内部调用绕过，且长度上限需要
        // 与接口文档保持一致，不能让空白内容进入 embedding 调用产生无意义向量。
        if (request == null) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "入库请求不能为空");
        }
        String content = request.getContent() == null ? "" : request.getContent().trim();
        if (content.isEmpty()) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "入库内容不能为空");
        }
        if (content.codePointCount(0, content.length()) > TEST_CONTENT_MAX_CHARS) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT,
                    "入库内容不能超过 " + TEST_CONTENT_MAX_CHARS + " 个字符");
        }
        String title = request.getTitle() == null ? "" : request.getTitle().trim();
        if (title.codePointCount(0, title.length()) > TEST_TITLE_MAX_CHARS) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT,
                    "标题不能超过 " + TEST_TITLE_MAX_CHARS + " 个字符");
        }
        VectorStore vectorStore = requireVectorStore(AiErrorCode.VECTOR_SYNC_FAILED);
        String collectionName = modelCatalog.collectionName();
        String embeddingModel = modelCatalog.embeddingModel();
        int embeddingDimension = modelCatalog.embeddingDimension();

        // 每次生成新的测试主键，长度 34（t:+32 位十六进制）小于 Milvus 主键列 36 字符上限；
        // 前缀与 menu: 隔离，调用方无法覆盖真实菜品向量。
        String docId = TEST_DOC_ID_PREFIX + UUID.randomUUID().toString().replace("-", "");
        StringBuilder textBuilder = new StringBuilder();
        appendField(textBuilder, "标题", title);
        appendField(textBuilder, "内容", content);
        String embeddingText = textBuilder.toString().trim();
        int contentLength = embeddingText.codePointCount(0, embeddingText.length());
        String contentHash = sha256Hex(embeddingText);

        // 登记表 source_id 为 NOT NULL；测试文档没有业务主键，用当前毫秒时间戳占位，
        // 仅用于排查，不参与检索过滤。
        long sourceId = System.currentTimeMillis();
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put(META_SOURCE_TYPE, SOURCE_TYPE_TEST_INGEST);
        metadata.put(META_SOURCE_ID, sourceId);
        metadata.put(META_CONTENT_HASH, contentHash);
        // 测试文档同样记录写入时刻，保持与菜单文档的 metadata 结构一致，便于统一排查。
        metadata.put(META_SNAPSHOT_AT, Instant.now().toString());
        metadata.put(META_EMBEDDING_MODEL, embeddingModel);
        metadata.put(META_EMBEDDING_DIMENSION, embeddingDimension);
        metadata.put(META_SCHEMA_VERSION, SCHEMA_VERSION);
        putIfText(metadata, META_TITLE, title);
        Document document = Document.builder()
                .id(docId)
                .text(embeddingText)
                .metadata(metadata)
                .build();

        AiVectorDocumentDO registryRow = new AiVectorDocumentDO();
        registryRow.setCollectionName(collectionName);
        registryRow.setSourceType(SOURCE_TYPE_TEST_INGEST);
        registryRow.setSourceId(sourceId);
        // 测试向量不属于任何档口，window_id 保持 NULL：窗口级增量同步只按菜单来源与窗口
        // 反查登记行，因此不会把诊断数据当成菜单文档删除；它们仍由菜单全量同步按过期文档清理。
        registryRow.setDocId(docId);
        registryRow.setContentHash(contentHash);
        registryRow.setEmbeddingModel(embeddingModel);
        registryRow.setEmbeddingDimension(embeddingDimension);
        registryRow.setSchemaVersion(SCHEMA_VERSION);

        try {
            // 虽然新主键不会碰撞，仍沿用同步路径的 delete-before-add 顺序：先删登记再删向量，
            // 与 MilvusVectorStore 不支持 upsert 的实现约束保持一致，也便于验证删除链路可用。
            vectorDocumentMapper.deleteByDocIds(collectionName, List.of(docId));
            vectorStore.delete(List.of(docId));
            vectorStore.add(List.of(document));
            try {
                // 登记写入失败时，刚写入的向量会成为没有账本的孤儿，因此尽力删除后再抛出，
                // 由外层统一收敛为 VECTOR_SYNC_FAILED，避免返回假成功。
                vectorDocumentMapper.upsert(registryRow);
            } catch (RuntimeException registryException) {
                try {
                    vectorStore.delete(List.of(docId));
                } catch (RuntimeException cleanupException) {
                    // 清理失败只附加为抑制异常，不能覆盖真正导致失败的原因。
                    registryException.addSuppressed(cleanupException);
                }
                throw registryException;
            }
            long durationMs = (System.nanoTime() - startedNanos) / 1_000_000L;
            log.info("测试向量入库完成，collection={}, docId={}, model={}, dim={}, contentLength={}, durationMs={}",
                    collectionName, docId, embeddingModel, embeddingDimension, contentLength, durationMs);
            return new AiVectorTestIngestResponse(collectionName, docId, SOURCE_TYPE_TEST_INGEST,
                    embeddingModel, embeddingDimension, SCHEMA_VERSION, contentHash, contentLength, durationMs);
        } catch (BusinessException exception) {
            // requireVectorStore 抛出的 503 已带明确错误码与提示，直接透传。
            throw exception;
        } catch (RuntimeException exception) {
            // Ollama embedding 不可达、模型缺失、Milvus 连接或写入失败等统一收敛为 503，
            // 详细堆栈只写服务端日志，不向调用方暴露内部地址。
            log.error("测试向量入库失败，collection={}, docId={}, model={}",
                    collectionName, docId, embeddingModel, exception);
            throw new BusinessException(AiErrorCode.VECTOR_SYNC_FAILED);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public AiVectorTestSearchResponse searchTestVectors(AiVectorTestSearchRequest request) {
        long startedNanos = System.nanoTime();
        // 与菜单检索一致，服务层再次校验参数，避免内部调用绕过 Bean Validation。
        if (request == null) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "搜索请求不能为空");
        }
        String rawQuery = request.getQuery();
        String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.isEmpty()) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "搜索词不能为空");
        }
        AiProperties.Search searchProperties = aiProperties.getVector().getSearch();
        int queryChars = query.codePointCount(0, query.length());
        if (queryChars > searchProperties.getMaxQueryChars()) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT,
                    "搜索词不能超过 " + searchProperties.getMaxQueryChars() + " 个字符");
        }
        int topK = request.getTopK() == null ? searchProperties.getDefaultTopK() : request.getTopK();
        if (topK < 1 || topK > searchProperties.getMaxTopK()) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT,
                    "topK 必须在 1 到 " + searchProperties.getMaxTopK() + " 之间");
        }
        double threshold = request.getMinSimilarity() == null
                ? searchProperties.getMinSimilarity() : request.getMinSimilarity();
        if (Double.isNaN(threshold) || threshold < 0.0 || threshold > 1.0) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "相似度阈值必须在 0 到 1 之间");
        }
        VectorStore vectorStore = requireVectorStore(AiErrorCode.VECTOR_UNAVAILABLE);
        try {
            // 固定过滤 test_ingest 来源，测试检索不会返回真实菜品向量；表达式由
            // FilterExpressionBuilder 生成，不接受调用方传入原始过滤字符串。
            FilterExpressionBuilder builder = new FilterExpressionBuilder();
            Filter.Expression filter = builder.eq(META_SOURCE_TYPE, SOURCE_TYPE_TEST_INGEST).build();
            SearchRequest searchRequest = SearchRequest.builder()
                    .query(query)
                    .topK(topK)
                    .similarityThreshold(threshold)
                    .filterExpression(filter)
                    .build();
            List<Document> documents = vectorStore.similaritySearch(searchRequest);
            List<AiVectorTestSearchHit> hits = documents == null
                    ? List.of()
                    : documents.stream().map(this::toTestHit).toList();
            metrics.vectorSearchFinished("test", true, elapsedMillis(startedNanos), hits.size());
            return new AiVectorTestSearchResponse(query, topK, threshold, hits);
        } catch (BusinessException exception) {
            // 透传明确业务异常，避免被下方 RuntimeException 分支误包成 503。
            throw exception;
        } catch (RuntimeException exception) {
            // Milvus 不可达、集合缺失或 embedding 调用失败统一返回 503，详细原因只写日志。
            metrics.vectorSearchFinished("test", false, elapsedMillis(startedNanos), 0);
            log.error("测试向量检索失败，collection={}, embeddingModel={}, topK={}, threshold={}",
                    modelCatalog.collectionName(), modelCatalog.embeddingModel(), topK, threshold, exception);
            throw new BusinessException(AiErrorCode.VECTOR_UNAVAILABLE);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public AiVectorTestCleanupResponse cleanupTestDocuments() {
        long startedNanos = System.nanoTime();
        VectorStore vectorStore = requireVectorStore(AiErrorCode.VECTOR_SYNC_FAILED);
        String collectionName = modelCatalog.collectionName();
        try {
            // 只读取 test_ingest 来源的登记行：真实菜单文档不在清理范围内，即使清理
            // 中断也不会影响菜单检索与下一次同步。
            List<AiVectorDocumentDO> rows = vectorDocumentMapper.selectByCollectionAndSourceType(
                    collectionName, SOURCE_TYPE_TEST_INGEST);
            List<String> docIds = rows.stream()
                    .map(AiVectorDocumentDO::getDocId)
                    .filter(docId -> docId != null && !docId.isBlank())
                    .toList();
            // 复用同步链路的删除顺序：先删 Milvus 向量、再删登记行，保证失败后仍能
            // 通过登记行重新定位并重试清理。
            int deleted = removeStaleDocuments(vectorStore, collectionName, docIds);
            long durationMs = elapsedMillis(startedNanos);
            log.info("测试向量清理完成，collection={}, deleted={}, durationMs={}",
                    collectionName, deleted, durationMs);
            return new AiVectorTestCleanupResponse(collectionName, deleted, durationMs);
        } catch (BusinessException exception) {
            // 向量库未启用等业务异常保留明确错误码，不误包成同步失败。
            throw exception;
        } catch (RuntimeException exception) {
            log.error("测试向量清理失败，collection={}", collectionName, exception);
            throw new BusinessException(AiErrorCode.VECTOR_SYNC_FAILED);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public AiVectorSearchResponse searchMenu(AiVectorSearchRequest request) {
        long startedNanos = System.nanoTime();
        // 服务层再次校验关键边界：Controller 的 Bean Validation 可能被内部调用绕过，
        // 且 topK 上限、查询长度上限来自可配置属性，不能只依赖静态注解。
        if (request == null) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "搜索请求不能为空");
        }
        String rawQuery = request.getQuery();
        String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.isEmpty()) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "搜索词不能为空");
        }
        AiProperties.Search searchProperties = aiProperties.getVector().getSearch();
        int queryChars = query.codePointCount(0, query.length());
        if (queryChars > searchProperties.getMaxQueryChars()) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT,
                    "搜索词不能超过 " + searchProperties.getMaxQueryChars() + " 个字符");
        }
        int topK = request.getTopK() == null ? searchProperties.getDefaultTopK() : request.getTopK();
        if (topK < 1 || topK > searchProperties.getMaxTopK()) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT,
                    "topK 必须在 1 到 " + searchProperties.getMaxTopK() + " 之间");
        }
        double threshold = request.getMinSimilarity() == null
                ? searchProperties.getMinSimilarity() : request.getMinSimilarity();
        if (Double.isNaN(threshold) || threshold < 0.0 || threshold > 1.0) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "相似度阈值必须在 0 到 1 之间");
        }
        // 过滤 ID 只允许正整数：Bean Validation 可能被内部调用绕过，服务层必须再夹一次。
        // 菜品向量本身是公开只读域，这里校验的是过滤条件的合法性，不涉及私有数据范围。
        if ((request.getWindowId() != null && request.getWindowId() <= 0)
                || (request.getRestaurantId() != null && request.getRestaurantId() <= 0)
                || (request.getCategoryId() != null && request.getCategoryId() <= 0)) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "过滤条件 ID 必须为正数");
        }
        VectorStore vectorStore = requireVectorStore(AiErrorCode.VECTOR_UNAVAILABLE);
        try {
            // 每次请求新建 Builder，避免共享可变表达式状态；过滤值由转换器做 JSON 转义，
            // 不接受调用方传入原始 Milvus 表达式，防止过滤表达式注入。
            FilterExpressionBuilder builder = new FilterExpressionBuilder();
            FilterExpressionBuilder.Op condition =
                    builder.eq(META_SOURCE_TYPE, SOURCE_TYPE_MENU_PRODUCT);
            if (request.getWindowId() != null) {
                condition = builder.and(condition, builder.eq(META_WINDOW_ID, request.getWindowId()));
            }
            if (request.getRestaurantId() != null) {
                condition = builder.and(condition, builder.eq(META_RESTAURANT_ID, request.getRestaurantId()));
            }
            if (request.getCategoryId() != null) {
                condition = builder.and(condition, builder.eq(META_CATEGORY_ID, request.getCategoryId()));
            }
            Filter.Expression filter = condition.build();
            SearchRequest searchRequest = SearchRequest.builder()
                    .query(query)
                    .topK(topK)
                    .similarityThreshold(threshold)
                    .filterExpression(filter)
                    .build();
            List<Document> documents = vectorStore.similaritySearch(searchRequest);
            List<AiVectorSearchHit> hits = documents == null
                    ? List.of()
                    : documents.stream().map(this::toHit).toList();
            // 记录检索耗时与命中条数：命中数长期偏低通常意味着阈值或向量质量退化。
            metrics.vectorSearchFinished("menu", true, elapsedMillis(startedNanos), hits.size());
            return new AiVectorSearchResponse(query, topK, threshold, hits);
        } catch (BusinessException exception) {
            // 本 try 块内目前不会主动抛业务异常；保留透传以防后续扩展时误包 503。
            throw exception;
        } catch (RuntimeException exception) {
            // Milvus 不可达、集合不存在、embedding 模型缺失或超时都收敛为 503，
            // 详细原因只写服务端日志，便于排查同时避免向调用方泄露内部地址。
            metrics.vectorSearchFinished("menu", false, elapsedMillis(startedNanos), 0);
            log.error("菜单语义检索失败，collection={}, embeddingModel={}, topK={}, threshold={}",
                    modelCatalog.collectionName(), modelCatalog.embeddingModel(), topK, threshold, exception);
            throw new BusinessException(AiErrorCode.VECTOR_UNAVAILABLE);
        }
    }

    /**
     * 执行一次全局菜单向量差量同步。
     *
     * <p>调用方必须已持有分布式同步租约。本方法只负责「读取全部窗口快照 → 读取全量登记
     * → 交给 {@link #applyDifference} 写入」的编排；差量判决与写入顺序与窗口级、菜品级
     * 增量完全共用，避免两条路径各写一套规则导致口径漂移。</p>
     *
     * @param force 是否强制重建全部有效文档
     * @return 同步结果摘要
     */
    private AiVectorSyncResponse executeSync(boolean force) {
        long startedNanos = System.nanoTime();
        VectorStore vectorStore = requireVectorStore(AiErrorCode.VECTOR_SYNC_FAILED);
        String collectionName = modelCatalog.collectionName();
        String embeddingModel = modelCatalog.embeddingModel();
        int embeddingDimension = modelCatalog.embeddingDimension();
        try {
            // 1. 先完整读取商品快照再开始写向量：读取中途失败时不改动现有索引，
            // 避免半份快照被当成“全部菜品”从而误删其它窗口的向量。
            Map<Long, ProductSearchDocument> sourceDocuments = loadSourceDocuments();
            // 本次同步的快照时间只取一次：它代表「这批数据从商品服务读到的时刻」，
            // 而不是逐条 embedding 的完成时刻，避免同一批文档因处理先后出现不同新鲜度。
            Instant snapshotAt = Instant.now();
            // 2. 构造目标文档集合；菜名为空的异常数据跳过并告警，其旧向量会按“已消失”清理。
            Map<String, PreparedMenuDocument> desired = prepareDocuments(
                    sourceDocuments, collectionName, embeddingModel, embeddingDimension, snapshotAt);
            // 3. 读取当前集合的登记账本，按 docId 比对差量。
            Map<String, AiVectorDocumentDO> registered = new LinkedHashMap<>();
            for (AiVectorDocumentDO row : vectorDocumentMapper.selectByCollection(collectionName)) {
                registered.put(row.getDocId(), row);
            }
            // 4. 清理已消失文档、重建变更文档；分块写入，失败由下一轮对账修复。
            SyncOutcome outcome = applyDifference(vectorStore, collectionName, desired, registered,
                    embeddingModel, embeddingDimension, force);
            long durationMs = (System.nanoTime() - startedNanos) / 1_000_000L;
            // 只有全局同步推进「最近一次成功同步时间」与文档总数 Gauge：窗口级/菜品级增量
            // 的文档数只是局部口径，写入这两个 Gauge 会让新鲜度与总量指标失真。
            metrics.vectorSyncFinished(true, durationMs, desired.size());
            log.info("菜单向量同步完成，collection={}, model={}, dim={}, force={}, total={}, indexed={}, "
                            + "skipped={}, removed={}, durationMs={}",
                    collectionName, embeddingModel, embeddingDimension, force, desired.size(),
                    outcome.indexed(), outcome.skipped(), outcome.removed(), durationMs);
            return buildSyncResponse(collectionName, embeddingModel, embeddingDimension, force,
                    desired.size(), outcome, durationMs);
        } catch (BusinessException exception) {
            // requireVectorStore 抛出的“向量库未启用”等已带明确错误码与提示，直接透传。
            throw exception;
        } catch (RuntimeException exception) {
            metrics.vectorSyncFinished(false, elapsedMillis(startedNanos), 0);
            log.error("菜单向量同步失败，collection={}, model={}, force={}",
                    collectionName, embeddingModel, force, exception);
            throw new BusinessException(AiErrorCode.VECTOR_SYNC_FAILED);
        }
    }

    /**
     * 执行一次窗口级增量同步。
     *
     * <p>调用方必须已持有分布式同步租约。与全量同步的差别只在「范围」：商品快照只读
     * 这一个窗口，登记行也只读这个窗口，因此 {@code applyDifference} 的删除范围被
     * 天然限制在窗口内，不会波及其它窗口的向量。</p>
     *
     * <p>窗口已停用时商品服务返回空快照，此时 {@code desired} 为空、{@code registered}
     * 非空，差量结果就是把该窗口全部向量和登记删掉。</p>
     *
     * @param windowId 档口 ID
     * @return 本窗口的同步结果摘要
     */
    private AiVectorSyncResponse executeWindowSync(Long windowId) {
        long startedNanos = System.nanoTime();
        VectorStore vectorStore = requireVectorStore(AiErrorCode.VECTOR_SYNC_FAILED);
        String collectionName = modelCatalog.collectionName();
        String embeddingModel = modelCatalog.embeddingModel();
        int embeddingDimension = modelCatalog.embeddingDimension();
        try {
            Map<Long, ProductSearchDocument> sourceDocuments = loadWindowSnapshot(windowId);
            Map<String, PreparedMenuDocument> desired = prepareDocuments(
                    sourceDocuments, collectionName, embeddingModel, embeddingDimension, Instant.now());
            Map<String, AiVectorDocumentDO> registered = new LinkedHashMap<>();
            for (AiVectorDocumentDO row : vectorDocumentMapper.selectByWindow(
                    collectionName, SOURCE_TYPE_MENU_PRODUCT, windowId)) {
                registered.put(row.getDocId(), row);
            }
            SyncOutcome outcome = applyDifference(vectorStore, collectionName, desired, registered,
                    embeddingModel, embeddingDimension, false);
            long durationMs = (System.nanoTime() - startedNanos) / 1_000_000L;
            log.info("菜单向量窗口同步完成，collection={}, windowId={}, total={}, indexed={}, "
                            + "skipped={}, removed={}, durationMs={}",
                    collectionName, windowId, desired.size(), outcome.indexed(), outcome.skipped(),
                    outcome.removed(), durationMs);
            return buildSyncResponse(collectionName, embeddingModel, embeddingDimension, false,
                    desired.size(), outcome, durationMs);
        } catch (BusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            log.error("菜单向量窗口同步失败，collection={}, windowId={}", collectionName, windowId, exception);
            throw new BusinessException(AiErrorCode.VECTOR_SYNC_FAILED);
        }
    }

    /**
     * 执行一次菜品级增量同步。
     *
     * <p>调用方必须已持有分布式同步租约。只回查这一条菜品快照，并只维护它对应的
     * {@code menu:{productId}} 文档；判决规则见 {@link #removeVanishedProduct}。</p>
     *
     * @param windowId  事件所属档口 ID
     * @param productId 菜品 ID
     * @return 本次同步结果摘要
     */
    private AiVectorSyncResponse executeProductSync(Long windowId, Long productId) {
        long startedNanos = System.nanoTime();
        VectorStore vectorStore = requireVectorStore(AiErrorCode.VECTOR_SYNC_FAILED);
        String collectionName = modelCatalog.collectionName();
        String embeddingModel = modelCatalog.embeddingModel();
        int embeddingDimension = modelCatalog.embeddingDimension();
        try {
            String docId = DOC_ID_PREFIX + productId;
            // 先读登记行：菜品不可售时要靠它判断「删还是改刷所属窗口」。
            AiVectorDocumentDO existing = vectorDocumentMapper.selectByDocId(collectionName, docId);
            // 单菜品快照在菜品不可售时返回空列表，这是删除分支的判据；接口异常会抛出，
            // 不能被当成「菜品已下架」而误删仍在售的向量。
            List<ProductSearchDocument> snapshot = requireData(
                    productSearchSourceClient.loadProductDocument(internalScopeToken, windowId, productId),
                    "商品服务未返回菜品快照：" + productId);
            if (snapshot.isEmpty()) {
                return removeVanishedProduct(vectorStore, collectionName, embeddingModel,
                        embeddingDimension, windowId, productId, docId, existing, startedNanos);
            }
            if (snapshot.size() > 1) {
                throw new IllegalStateException("单菜品快照返回多条记录，productId=" + productId);
            }
            ProductSearchDocument source = snapshot.get(0);
            if (source.productId() == null || source.windowId() == null) {
                throw new IllegalStateException("商品快照缺少菜品或档口标识，productId=" + productId);
            }
            Map<Long, ProductSearchDocument> sourceDocuments = new LinkedHashMap<>();
            sourceDocuments.put(source.productId(), source);
            Map<String, PreparedMenuDocument> desired = prepareDocuments(
                    sourceDocuments, collectionName, embeddingModel, embeddingDimension, Instant.now());
            Map<String, AiVectorDocumentDO> registered = new LinkedHashMap<>();
            if (existing != null) {
                registered.put(existing.getDocId(), existing);
            }
            SyncOutcome outcome = applyDifference(vectorStore, collectionName, desired, registered,
                    embeddingModel, embeddingDimension, false);
            long durationMs = (System.nanoTime() - startedNanos) / 1_000_000L;
            log.info("菜单向量菜品同步完成，collection={}, windowId={}, productId={}, indexed={}, "
                            + "skipped={}, removed={}, durationMs={}",
                    collectionName, windowId, productId, outcome.indexed(), outcome.skipped(),
                    outcome.removed(), durationMs);
            return buildSyncResponse(collectionName, embeddingModel, embeddingDimension, false,
                    desired.size(), outcome, durationMs);
        } catch (BusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            log.error("菜单向量菜品同步失败，collection={}, windowId={}, productId={}",
                    collectionName, windowId, productId, exception);
            throw new BusinessException(AiErrorCode.VECTOR_SYNC_FAILED);
        }
    }

    /**
     * 处理「菜品快照为空」的三种情况。
     *
     * <p>判断依据是登记行本身，而不是猜测：从未登记过的菜品没有向量可删；登记行属于
     * 其它窗口时说明菜品仍在售（只是换到别的档口），删掉会误删有效向量，改为按登记行
     * 所属窗口做一次窗口级刷新让数据自愈；其余情况按已下架删除。</p>
     *
     * <p>迁移前的历史登记行 {@code window_id} 为 NULL。商品表不支持把菜品迁移到别的
     * 窗口，因此这类行只可能属于事件窗口，与「窗口一致」同样按删除处理。</p>
     *
     * @param vectorStore        向量库
     * @param collectionName     集合名
     * @param embeddingModel     embedding 模型名
     * @param embeddingDimension 向量维度
     * @param windowId           事件所属档口 ID
     * @param productId          菜品 ID
     * @param docId              该菜品的向量主键
     * @param existing           该主键的登记行，未登记时为 null
     * @param startedNanos       本次同步开始时间（纳秒），用于统计耗时
     * @return 本次处理结果摘要
     */
    private AiVectorSyncResponse removeVanishedProduct(VectorStore vectorStore, String collectionName,
                                                       String embeddingModel, int embeddingDimension,
                                                       Long windowId, Long productId, String docId,
                                                       AiVectorDocumentDO existing, long startedNanos) {
        if (existing == null) {
            // 从未登记过：没有向量可删，事件到此结束，不产生任何写操作。
            long durationMs = (System.nanoTime() - startedNanos) / 1_000_000L;
            log.debug("菜品未在向量集合中登记，跳过删除，windowId={}, productId={}", windowId, productId);
            return buildSyncResponse(collectionName, embeddingModel, embeddingDimension, false, 0,
                    new SyncOutcome(0, 0, 0), durationMs);
        }
        Long registeredWindowId = existing.getWindowId();
        if (registeredWindowId != null && !registeredWindowId.equals(windowId)) {
            log.info("菜品事件窗口与登记窗口不一致，改为刷新登记窗口，productId={}, eventWindowId={}, "
                    + "registryWindowId={}", productId, windowId, registeredWindowId);
            return executeWindowSync(registeredWindowId);
        }
        // 先删向量、再删登记：顺序与全量同步一致，避免登记消失后无法定位残留向量。
        int removed = removeStaleDocuments(vectorStore, collectionName, List.of(docId));
        long durationMs = (System.nanoTime() - startedNanos) / 1_000_000L;
        log.info("菜品已不在售，删除向量，collection={}, windowId={}, productId={}, removed={}, durationMs={}",
                collectionName, windowId, productId, removed, durationMs);
        return buildSyncResponse(collectionName, embeddingModel, embeddingDimension, false, 0,
                new SyncOutcome(0, 0, removed), durationMs);
    }

    /**
     * 在给定文档范围内计算差量并写入 Milvus 与登记表。
     *
     * <p>三条同步路径（全量、窗口级、菜品级）共用本方法，差别只在传入的范围：
     * {@code desired} 是本次应有的文档，{@code registered} 是同范围内的现有登记。
     * 因此窗口级同步天然不会删除其它窗口的向量，也不需要为每条路径重写删除规则。</p>
     *
     * <p>方法内不做事务：embedding 是远程调用，长事务会占用连接与锁；分块提交加
     * 幂等重跑是本场景更合适的失败恢复方式，失败批次由下一轮对账补齐。</p>
     *
     * @param vectorStore       向量库
     * @param collectionName    集合名
     * @param desired           本次范围内应有的文档
     * @param registered        同范围内的现有登记行
     * @param embeddingModel    当前 embedding 模型名
     * @param embeddingDimension 当前向量维度
     * @param force             是否忽略四项判据强制重建
     * @return 写入结果摘要
     */
    private SyncOutcome applyDifference(VectorStore vectorStore, String collectionName,
                                        Map<String, PreparedMenuDocument> desired,
                                        Map<String, AiVectorDocumentDO> registered,
                                        String embeddingModel, int embeddingDimension, boolean force) {
        // 1. 范围内已不存在的文档需要删除。范围外的登记不在 registered 中，因此不会被误删。
        List<String> staleDocIds = new ArrayList<>();
        for (String docId : registered.keySet()) {
            if (!desired.containsKey(docId)) {
                staleDocIds.add(docId);
            }
        }
        int removed = removeStaleDocuments(vectorStore, collectionName, staleDocIds);

        // 2. 判断需要新增/重建的文档；强制重建时全部进入待处理列表。
        List<PreparedMenuDocument> toIndex = new ArrayList<>();
        int skipped = 0;
        for (PreparedMenuDocument candidate : desired.values()) {
            AiVectorDocumentDO existing = registered.get(candidate.docId());
            if (!force && isUpToDate(existing, candidate, embeddingModel, embeddingDimension)) {
                skipped++;
                continue;
            }
            toIndex.add(candidate);
        }

        // 3. 分批写入：每批独立成功，失败时已完成批次保留，下一轮只补剩余项。
        int indexed = indexDocuments(vectorStore, collectionName, toIndex);
        return new SyncOutcome(indexed, skipped, removed);
    }

    /**
     * 按统一字段顺序组装同步结果摘要。
     *
     * <p>三条路径的响应结构相同，只是口径不同：全量是全部文档，窗口级是本窗口文档，
     * 菜品级是单条文档。响应里不带范围字段，避免改动既有契约；范围信息记录在日志中。</p>
     *
     * @param collectionName     集合名
     * @param embeddingModel     embedding 模型名
     * @param embeddingDimension 向量维度
     * @param force              是否强制重建
     * @param totalDocuments     本次范围内的目标文档数
     * @param outcome            差量写入结果
     * @param durationMs         耗时毫秒
     * @return 同步结果摘要
     */
    private AiVectorSyncResponse buildSyncResponse(String collectionName, String embeddingModel,
                                                   int embeddingDimension, boolean force,
                                                   int totalDocuments, SyncOutcome outcome,
                                                   long durationMs) {
        return new AiVectorSyncResponse(collectionName, embeddingModel, embeddingDimension,
                SCHEMA_VERSION, force, totalDocuments, outcome.indexed(), outcome.skipped(),
                outcome.removed(), durationMs);
    }

    /**
     * 尝试获取同步租约。
     *
     * <p>租约时长来自配置；Redis 不可用或已被其它实例持有时返回 null，由调用方决定
     * 抛冲突还是安静跳过，不在此处吞掉问题或退化为无锁并行。</p>
     *
     * @return 租约句柄；未抢到时为 null
     */
    private ScheduledTaskLock.Lease tryAcquireSyncLease() {
        int leaseSeconds = aiProperties.getVector().getMenu().getLockLeaseSeconds();
        return scheduledTaskLock.tryAcquire(SYNC_LOCK_TASK, Duration.ofSeconds(leaseSeconds));
    }

    /**
     * 尝试获取增量同步租约（窗口级 / 菜品级共用）。
     *
     * <p>锁键与全量同步相同，因此增量与全量天然互斥：全量持锁期间到达的增量事件会拿到
     * null 并安静跳过，避免增量用较新的快照写入后又被全量读到的旧快照覆盖。租约时长
     * 取配置的增量值（默认 20 秒），远短于全量的 600 秒，防止一次慢刷新把每日对账
     * 挡在门外。</p>
     *
     * @return 租约句柄；未抢到时为 null
     */
    private ScheduledTaskLock.Lease tryAcquireIncrementalLease() {
        int leaseSeconds = aiProperties.getVector().getMenu().getIncrementalLockLeaseSeconds();
        return scheduledTaskLock.tryAcquire(SYNC_LOCK_TASK, Duration.ofSeconds(leaseSeconds));
    }

    /**
     * 通过商品服务内部接口读取全部可检索窗口的菜品快照。
     *
     * <p>返回的 ApiResponse 必须为成功码且 data 非空；任何窗口读取失败都抛出异常，
     * 使整次同步中止，而不是使用不完整快照误删其它窗口的向量。同一 productId 若在
     * 不同窗口重复出现视为数据异常，直接失败，避免 docId 冲突导致后写入覆盖前者。</p>
     *
     * @return productId 到商品搜索文档的映射，保持读取顺序
     */
    private Map<Long, ProductSearchDocument> loadSourceDocuments() {
        List<Long> windowIds = requireData(
                productSearchSourceClient.listSearchableWindowIds(internalScopeToken),
                "商品服务未返回可检索窗口列表");
        Map<Long, ProductSearchDocument> byProductId = new LinkedHashMap<>();
        for (Long windowId : windowIds) {
            if (windowId == null) {
                continue;
            }
            // 复用单窗口读取逻辑：校验、去重与异常口径与窗口级增量完全一致。
            for (Map.Entry<Long, ProductSearchDocument> entry : loadWindowSnapshot(windowId).entrySet()) {
                if (byProductId.putIfAbsent(entry.getKey(), entry.getValue()) != null) {
                    throw new IllegalStateException("商品快照存在重复菜品，productId=" + entry.getKey());
                }
            }
        }
        return byProductId;
    }

    /**
     * 读取单个窗口的可检索菜品快照。
     *
     * <p>窗口停用或不在可检索范围时，商品服务返回空列表——这是窗口级同步删除该窗口
     * 全部向量的依据。接口失败则抛异常，不能把「查询失败」当成「窗口没有菜品」，
     * 否则一次网络抖动就会把整个窗口的向量清空。</p>
     *
     * <p>同一窗口内出现重复 productId 视为数据异常直接失败，避免后写入覆盖前者；
     * 窗口 ID 为空的行同样视为异常，不能带入 {@code window_id} 为空的登记。</p>
     *
     * @param windowId 档口 ID
     * @return productId 到商品快照的映射，保持商品服务返回顺序
     */
    private Map<Long, ProductSearchDocument> loadWindowSnapshot(Long windowId) {
        List<ProductSearchDocument> snapshot = requireData(
                productSearchSourceClient.loadWindowDocuments(internalScopeToken, windowId),
                "商品服务未返回窗口菜品快照：" + windowId);
        Map<Long, ProductSearchDocument> byProductId = new LinkedHashMap<>();
        for (ProductSearchDocument document : snapshot) {
            if (document == null || document.productId() == null || document.windowId() == null) {
                throw new IllegalStateException("商品快照缺少菜品或档口标识，windowId=" + windowId);
            }
            if (byProductId.putIfAbsent(document.productId(), document) != null) {
                throw new IllegalStateException("商品快照存在重复菜品，productId=" + document.productId());
            }
        }
        return byProductId;
    }

    /**
     * 把商品快照转换为待写入的向量文档与登记行。
     *
     * <p>菜名为空的文档无法构成有效语义文本，跳过并记录告警；对应旧向量会在差量清理中
     * 被移除。docId 使用 {@code menu:{productId}}，长度超过 Milvus 主键列 36 字符时
     * 直接失败，说明 productId 超出设计预期，不能截断（截断会造成主键碰撞）。</p>
     *
     * @param sourceDocuments   商品快照
     * @param collectionName    目标集合名
     * @param embeddingModel    当前 embedding 模型名
     * @param embeddingDimension 当前向量维度
     * @param snapshotAt        本次商品快照的读取时刻，写入 metadata 供检索方判断新鲜度
     * @return docId 到待写入文档的映射
     */
    private Map<String, PreparedMenuDocument> prepareDocuments(Map<Long, ProductSearchDocument> sourceDocuments,
                                                               String collectionName,
                                                               String embeddingModel,
                                                               int embeddingDimension,
                                                               Instant snapshotAt) {
        Map<String, PreparedMenuDocument> desired = new LinkedHashMap<>();
        for (ProductSearchDocument source : sourceDocuments.values()) {
            if (source.productName() == null || source.productName().isBlank()) {
                log.warn("跳过缺少菜名的菜品向量写入，productId={}", source.productId());
                continue;
            }
            String docId = DOC_ID_PREFIX + source.productId();
            if (docId.length() > MILVUS_DOC_ID_MAX_LENGTH) {
                throw new IllegalStateException("向量文档主键超过 36 字符，productId=" + source.productId());
            }
            String text = buildEmbeddingText(source);
            String contentHash = sha256Hex(text);
            Map<String, Object> metadata = buildMetadata(
                    source, contentHash, embeddingModel, embeddingDimension, snapshotAt);
            Document vectorDocument = Document.builder()
                    .id(docId)
                    .text(text)
                    .metadata(metadata)
                    .build();
            AiVectorDocumentDO registryRow = new AiVectorDocumentDO();
            registryRow.setCollectionName(collectionName);
            registryRow.setSourceType(SOURCE_TYPE_MENU_PRODUCT);
            registryRow.setSourceId(source.productId());
            // 窗口 ID 是后续窗口级增量删除的唯一定位依据；每次写入都回填，菜品换窗口后
            // 登记行会自行纠正到新窗口，避免旧窗口刷新时漏删或新窗口刷新时误删。
            registryRow.setWindowId(source.windowId());
            registryRow.setDocId(docId);
            registryRow.setContentHash(contentHash);
            registryRow.setEmbeddingModel(embeddingModel);
            registryRow.setEmbeddingDimension(embeddingDimension);
            registryRow.setSchemaVersion(SCHEMA_VERSION);
            desired.put(docId, new PreparedMenuDocument(docId, vectorDocument, registryRow));
        }
        return desired;
    }

    /**
     * 拼接用于 embedding 的菜品文本。
     *
     * <p>只包含稳定的语义字段：菜名、分类、档口、餐厅、位置、描述；不包含价格、图片
     * 地址、上下架状态等易变或非语义字段，避免价格调整触发无意义的向量重建，也避免
     * 向模型输入编号类噪音。字段顺序固定，字段内容 trim 后输出，空字段跳过。</p>
     *
     * @param source 商品快照
     * @return 规范化后的 embedding 文本
     */
    private String buildEmbeddingText(ProductSearchDocument source) {
        StringBuilder builder = new StringBuilder();
        appendField(builder, "菜品名称", source.productName());
        appendField(builder, "分类", source.categoryName());
        appendField(builder, "档口", source.windowName());
        appendField(builder, "餐厅", source.restaurantName());
        appendField(builder, "餐厅位置", source.restaurantLocation());
        appendField(builder, "菜品描述", source.description());
        return builder.toString().trim();
    }

    /**
     * 追加一行「字段名：值」，空值不写入，保持不同菜品文本结构一致。
     *
     * @param builder 文本构造器
     * @param label   字段中文名
     * @param value   字段值，可空
     */
    private void appendField(StringBuilder builder, String label, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        builder.append(label).append('：').append(value.trim()).append('\n');
    }

    /**
     * 构造写入 Milvus 文档的平铺 metadata。
     *
     * <p>metadata 只放字符串、整数、长整数与数字字符串：Milvus 的 JSON 字段用于过滤
     * 和结果回显，嵌套对象或 null 值既无必要也容易在序列化后产生差异。价格用
     * {@link BigDecimal#toPlainString()} 以字符串保存，避免 JSON 浮点往返导致精度变化；
     * 同时写入 contentHash、embeddingModel、embeddingDimension、schemaVersion，满足
     * ADR-0001 对向量 metadata 至少包含来源 ID、内容哈希、模型、维度、版本的要求；
     * 另写入 snapshotAt 快照时间，满足检索消费契约对「数据新鲜度可判断」的要求。</p>
     *
     * @param source             商品快照
     * @param contentHash        向量化文本哈希
     * @param embeddingModel     embedding 模型名
     * @param embeddingDimension 向量维度
     * @param snapshotAt         本次商品快照读取时刻，以 ISO-8601 UTC 字符串写入，供检索方判断新鲜度
     * @return 不含 null 值的 metadata 映射
     */
    private Map<String, Object> buildMetadata(ProductSearchDocument source, String contentHash,
                                              String embeddingModel, int embeddingDimension,
                                              Instant snapshotAt) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put(META_SOURCE_TYPE, SOURCE_TYPE_MENU_PRODUCT);
        metadata.put(META_SOURCE_ID, source.productId());
        metadata.put(META_CONTENT_HASH, contentHash);
        // 快照时间用于检索侧判断候选数据的新旧：只表示「这份字段是什么时候从商品服务读到的」，
        // 不代表商品当前状态。存 ISO-8601 UTC 字符串而不是毫秒数，便于调用方直接展示与比较。
        metadata.put(META_SNAPSHOT_AT, snapshotAt.toString());
        metadata.put(META_EMBEDDING_MODEL, embeddingModel);
        metadata.put(META_EMBEDDING_DIMENSION, embeddingDimension);
        metadata.put(META_SCHEMA_VERSION, SCHEMA_VERSION);
        metadata.put(META_PRODUCT_ID, source.productId());
        putIfText(metadata, META_PRODUCT_NAME, source.productName());
        putIfText(metadata, META_DESCRIPTION, source.description());
        if (source.categoryId() != null) {
            metadata.put(META_CATEGORY_ID, source.categoryId());
        }
        putIfText(metadata, META_CATEGORY_NAME, source.categoryName());
        metadata.put(META_WINDOW_ID, source.windowId());
        putIfText(metadata, META_WINDOW_NAME, source.windowName());
        if (source.restaurantId() != null) {
            // 餐厅归属在极旧数据上可能为空；Document.Builder 禁止 metadata 含 null 值。
            metadata.put(META_RESTAURANT_ID, source.restaurantId());
        }
        putIfText(metadata, META_RESTAURANT_NAME, source.restaurantName());
        putIfText(metadata, META_RESTAURANT_LOCATION, source.restaurantLocation());
        if (source.price() != null) {
            metadata.put(META_PRICE, source.price().toPlainString());
        }
        putIfText(metadata, META_IMAGE_URL, source.imageUrl());
        if (source.sortOrder() != null) {
            metadata.put(META_SORT_ORDER, source.sortOrder());
        }
        // Document.Builder 要求 metadata 不能含 null 键或值；上面的 putIfText 与判空已保证。
        return metadata;
    }

    /**
     * 仅当文本非空时写入 metadata，避免 null 值与空白噪音。
     *
     * @param metadata 目标映射
     * @param key      字段名
     * @param value    字段值
     */
    private void putIfText(Map<String, Object> metadata, String key, String value) {
        if (value != null && !value.isBlank()) {
            metadata.put(key, value);
        }
    }

    /**
     * 计算 UTF-8 文本的 SHA-256 十六进制摘要。
     *
     * @param text 待摘要文本
     * @return 64 位小写十六进制字符串
     */
    private String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            // JDK 标准实现必然提供 SHA-256；出现该异常说明运行环境损坏，无法继续安全同步。
            throw new IllegalStateException("当前运行环境不支持 SHA-256", exception);
        }
    }

    /**
     * 判断登记行是否与当前待写入文档完全一致。
     *
     * <p>要求内容哈希、模型、维度、结构版本四项全部一致才可跳过：任意一项变化都会
     * 改变向量空间或 metadata 结构，必须重建。登记行字段可能由历史版本写入为 null，
     * 使用常量比较避免空指针。</p>
     *
     * @param existing           登记行，可为空（表示未登记）
     * @param candidate          当前待写入文档
     * @param embeddingModel     当前模型名
     * @param embeddingDimension 当前维度
     * @return true 表示无需重建
     */
    private boolean isUpToDate(AiVectorDocumentDO existing, PreparedMenuDocument candidate,
                               String embeddingModel, int embeddingDimension) {
        if (existing == null) {
            return false;
        }
        AiVectorDocumentDO row = candidate.registryRow();
        return SCHEMA_VERSION.equals(existing.getSchemaVersion())
                && Integer.valueOf(embeddingDimension).equals(existing.getEmbeddingDimension())
                && embeddingModel.equals(existing.getEmbeddingModel())
                && row.getContentHash().equals(existing.getContentHash());
    }

    /**
     * 删除快照中已消失菜品的向量与登记。
     *
     * <p>顺序固定为“先删向量、成功后删登记”：若先删登记而删向量失败，下一轮同步
     * 将无法从登记表发现这条向量，造成 Milvus 残留孤儿向量。每块失败都会抛出异常
     * 中止同步，已成功清理的块不受影响，下一轮会继续处理剩余登记。</p>
     *
     * @param vectorStore    向量库
     * @param collectionName 集合名
     * @param staleDocIds    已下架/不可检索的文档主键
     * @return 实际发起删除的向量数量
     */
    private int removeStaleDocuments(VectorStore vectorStore, String collectionName, List<String> staleDocIds) {
        if (staleDocIds.isEmpty()) {
            return 0;
        }
        int batchSize = aiProperties.getVector().getMenu().getBatchSize();
        int removed = 0;
        for (int from = 0; from < staleDocIds.size(); from += batchSize) {
            List<String> chunk = staleDocIds.subList(from, Math.min(from + batchSize, staleDocIds.size()));
            // 先删除 Milvus 中的向量；失败则保留登记，下一轮还能重新发现并重试删除。
            vectorStore.delete(chunk);
            // 向量删除成功后再清理登记行；即使登记删除失败，下一轮重复删不存在的向量也安全。
            vectorDocumentMapper.deleteByDocIds(collectionName, chunk);
            removed += chunk.size();
        }
        return removed;
    }

    /**
     * 分批删除旧向量、重新 embedding 并写回登记。
     *
     * <p>每批顺序：
     * <ol>
     *   <li>先删登记行，使该文档在账本中变为“未同步”；后续任一步失败，下一轮都会重算。</li>
     *   <li>删除 Milvus 中可能存在的旧主键，规避 Spring AI 2.1.0 MilvusVectorStore
     *       不支持 upsert、同主键 insert 会报重复的问题；对不存在的 id 删除也安全。</li>
     *   <li>调用 {@code vectorStore.add} 完成 embedding 与 insert。</li>
     *   <li>写回登记行；写入失败时下一轮会删除刚写入的向量并重新写入，保证最终一致。</li>
     * </ol>
     * 不在整次同步外加事务：embedding 是秒级远程调用，长时间事务会占用连接与锁；
     * 分块提交 + 幂等重跑是本场景更合适的失败恢复方式。</p>
     *
     * @param vectorStore    向量库
     * @param collectionName 集合名
     * @param toIndex        待写入文档列表
     * @return 成功写入的文档数
     */
    private int indexDocuments(VectorStore vectorStore, String collectionName,
                               List<PreparedMenuDocument> toIndex) {
        if (toIndex.isEmpty()) {
            return 0;
        }
        int batchSize = aiProperties.getVector().getMenu().getBatchSize();
        int indexed = 0;
        for (int from = 0; from < toIndex.size(); from += batchSize) {
            List<PreparedMenuDocument> batch = toIndex.subList(from, Math.min(from + batchSize, toIndex.size()));
            List<String> docIds = batch.stream().map(PreparedMenuDocument::docId).toList();
            // 第一步：让旧登记失效，确保后续写入失败时不会被误判为已同步。
            vectorDocumentMapper.deleteByDocIds(collectionName, docIds);
            // 第二步：清除待重建主键的旧向量，避免主键重复插入失败；新增文档此处为无操作。
            vectorStore.delete(docIds);
            // 第三步：批量 embedding 并写入 Milvus。
            List<Document> documents = batch.stream().map(PreparedMenuDocument::document).toList();
            vectorStore.add(documents);
            // 第四步：逐条写回登记；写回失败会抛出并由下一轮幂等修复。
            for (PreparedMenuDocument prepared : batch) {
                vectorDocumentMapper.upsert(prepared.registryRow());
            }
            indexed += batch.size();
        }
        return indexed;
    }

    /**
     * 获取 VectorStore；未装配时抛出带指定错误码的业务异常。
     *
     * <p>向量库未启用（例如 {@code AI_VECTORSTORE_TYPE=none}）属于部署配置状态，
     * 不应退化为空检索结果，也不应抛 500；按能力不可用返回 503。</p>
     *
     * @param errorCode 未装配时使用的错误码
     * @return 可用的 VectorStore
     */
    private VectorStore requireVectorStore(AiErrorCode errorCode) {
        VectorStore vectorStore = vectorStoreProvider.getIfAvailable();
        if (vectorStore == null) {
            log.error("VectorStore 未装配，无法执行向量操作；请检查 spring.ai.vectorstore.type 配置");
            throw new BusinessException(errorCode);
        }
        return vectorStore;
    }

    /**
     * 从商品服务统一响应中取出数据；失败时抛出异常供同步流程整体中止。
     *
     * @param response 商品服务响应
     * @param message  失败说明
     * @param <T>      数据类型
     * @return 响应数据
     */
    private <T> T requireData(ApiResponse<T> response, String message) {
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                || response.getData() == null) {
            throw new IllegalStateException(message);
        }
        return response.getData();
    }

    /**
     * 将测试文档检索结果映射为对外命中 DTO。
     *
     * <p>只读取测试文档写入的 title 与 contentHash 元数据，并把 Milvus 中保存的
     * 向量化文本原样返回，便于确认命中的确实是刚入库的测试文档。</p>
     *
     * @param document Spring AI 检索结果文档
     * @return 测试检索命中项
     */
    private AiVectorTestSearchHit toTestHit(Document document) {
        Map<String, Object> metadata = document.getMetadata() == null ? Map.of() : document.getMetadata();
        return new AiVectorTestSearchHit(
                document.getId(),
                asString(metadata.get(META_TITLE)),
                document.getText(),
                asString(metadata.get(META_CONTENT_HASH)),
                document.getScore());
    }

    /**
     * 将 Milvus 检索结果映射为对外命中 DTO。
     *
     * <p>metadata 经 Gson 往返后数字统一变成 Double 等 Number 类型，这里用兼容的
     * 转换方法还原为 Long / String / BigDecimal；单个字段格式异常不应让整次检索
     * 失败，因此解析失败返回 null 并记录告警。score 由 Spring AI 按 COSINE 相似度
     * 直接注入，值越大越相似。</p>
     *
     * <p>sourceType 与 snapshotAt 原样透传：它们是检索消费契约的一部分，调用方据此
     * 区分来源域并判断快照新鲜度；旧版本同步写入的文档没有 snapshotAt，此时返回
     * null，调用方应按「新鲜度未知」处理而不是当作刚刚同步。</p>
     *
     * @param document Spring AI 检索结果文档
     * @return 检索命中项
     */
    private AiVectorSearchHit toHit(Document document) {
        Map<String, Object> metadata = document.getMetadata() == null ? Map.of() : document.getMetadata();
        return new AiVectorSearchHit(
                document.getId(),
                asString(metadata.get(META_SOURCE_TYPE)),
                asString(metadata.get(META_SNAPSHOT_AT)),
                asLong(metadata.get(META_PRODUCT_ID)),
                asString(metadata.get(META_PRODUCT_NAME)),
                asString(metadata.get(META_DESCRIPTION)),
                asLong(metadata.get(META_CATEGORY_ID)),
                asString(metadata.get(META_CATEGORY_NAME)),
                asLong(metadata.get(META_WINDOW_ID)),
                asString(metadata.get(META_WINDOW_NAME)),
                asLong(metadata.get(META_RESTAURANT_ID)),
                asString(metadata.get(META_RESTAURANT_NAME)),
                asString(metadata.get(META_RESTAURANT_LOCATION)),
                asBigDecimal(metadata.get(META_PRICE)),
                asString(metadata.get(META_IMAGE_URL)),
                document.getScore());
    }

    /**
     * 将 metadata 中的数字或数字字符串转换为 Long。
     *
     * @param value 原始值
     * @return 转换结果；为空或格式非法时返回 null
     */
    private Long asLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(value.toString().trim());
        } catch (NumberFormatException exception) {
            log.warn("向量 metadata 中的长整数值格式非法：{}", value);
            return null;
        }
    }

    /**
     * 将 metadata 值转换为字符串；空值返回 null。
     *
     * @param value 原始值
     * @return 字符串或 null
     */
    private String asString(Object value) {
        return value == null ? null : value.toString();
    }

    /**
     * 将 metadata 中的价格转换为 BigDecimal。
     *
     * <p>写入时价格以十进制字符串保存；读取时兼容字符串与数字两种形式，非法格式
     * 返回 null，不让单条脏 metadata 拖垮整次检索。</p>
     *
     * @param value 原始值
     * @return 价格；为空或格式非法时返回 null
     */
    private BigDecimal asBigDecimal(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return new BigDecimal(value.toString().trim());
        } catch (NumberFormatException exception) {
            log.warn("向量 metadata 中的价格格式非法：{}", value);
            return null;
        }
    }

    /**
     * 计算从起始纳秒到当前的毫秒耗时，最小为 0。
     *
     * <p>用于指标登记：异常路径也要能拿到耗时，因此统一在方法入口记录起始值，
     * 而不是只在成功分支计算。</p>
     *
     * @param startedNanos {@link System#nanoTime()} 记录的起始时刻
     * @return 耗时毫秒数
     */
    private long elapsedMillis(long startedNanos) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos));
    }

    /**
     * 一次差量计算与写入的结果摘要。
     *
     * <p>三条同步路径（全量、窗口级、菜品级）共用同一结构，返回值只表达数量口径，
     * 不做范围标识；调用方需要区分范围时看日志里的 windowId 与 productId。</p>
     *
     * @param indexed 实际调用 embedding 并写入的文档数
     * @param skipped 四项判据一致、无需重建的文档数
     * @param removed 本次范围内删除的文档数
     */
    private record SyncOutcome(int indexed, int skipped, int removed) {
    }

    /**
     * 待写入文档的内部载体：同时持有 Milvus 文档与登记行，避免重复计算哈希和构造 metadata。
     *
     * @param docId       Milvus 文档主键
     * @param document    Spring AI 文档（文本 + metadata）
     * @param registryRow 对应的登记表行
     */
    private record PreparedMenuDocument(String docId, Document document, AiVectorDocumentDO registryRow) {
    }
}
