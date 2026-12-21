package com.hbue.ordering.ai.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.hbue.ordering.ai.config.AiKnowledgeProperties;
import com.hbue.ordering.ai.config.AiKnowledgeVectorStoreConfig.KnowledgeStore;
import com.hbue.ordering.ai.mapper.AiKnowledgeDocumentMapper;
import com.hbue.ordering.ai.mapper.AiVectorDocumentMapper;
import com.hbue.ordering.ai.model.AiKnowledgeDocumentDO;
import com.hbue.ordering.ai.model.AiVectorDocumentDO;
import com.hbue.ordering.ai.service.AiKnowledgeIndexService;
import com.hbue.ordering.ai.service.AiModelCatalog;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiKnowledgeDocumentParser;
import com.hbue.ordering.ai.support.AiKnowledgeTextChunker;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.ScheduledTaskLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识块索引。每篇文档使用独立租约，先解析成功再替换旧索引。
 * 向量库与数据库不能组成同一事务，失败保留状态供下一轮重新构建。
 */
@Service
public class AiKnowledgeIndexServiceImpl implements AiKnowledgeIndexService {
    /** 日志只记录文档编号与异常类型，不写入原件正文。 */
    private static final Logger log = LoggerFactory.getLogger(AiKnowledgeIndexServiceImpl.class);
    private static final String SOURCE = "knowledge_chunk";
    private final AiKnowledgeDocumentMapper documents;
    private final AiVectorDocumentMapper registry;
    private final ObjectProvider<KnowledgeStore> stores;
    private final AiKnowledgeProperties properties;
    private final AiModelCatalog catalog;
    private final ScheduledTaskLock locks;

    /**
     * 创建索引服务。
     * @param documents 知识文档台账
     * @param registry 向量块登记
     * @param stores 独立知识集合，关闭向量功能时为空
     * @param properties 切块与批次配置
     * @param catalog 当前向量模型与维度
     * @param locks 多实例共享租约
     */
    public AiKnowledgeIndexServiceImpl(AiKnowledgeDocumentMapper documents, AiVectorDocumentMapper registry,
                                       ObjectProvider<KnowledgeStore> stores, AiKnowledgeProperties properties,
                                       AiModelCatalog catalog, ScheduledTaskLock locks) {
        this.documents = documents;
        this.registry = registry;
        this.stores = stores;
        this.properties = properties;
        this.catalog = catalog;
        this.locks = locks;
    }

    /** 解析完成后按批写入向量和登记；失败时记录重试次数。 */
    @Override
    public int rebuild(long documentId, InputStream original) {
        try (var lease = acquire(documentId)) {
            var store = requireStore();
            var document = documents.selectActiveRecord(documentId);
            if (document == null || !Integer.valueOf(1).equals(document.getEnabled())) {
                throw new BusinessException(AiErrorCode.KNOWLEDGE_DOC_NOT_FOUND, "知识文档不存在或已停用");
            }
            updateStatus(document, "INDEXING", document.getRetryCount(), null);
            try {
                // 边解析边计算摘要：文件服务中的原件被替换但台账未更新时，本次索引失败，
                // 避免把与台账版本不符的内容写进向量库后仍被标记为 READY。
                MessageDigest digest = newDigest();
                var chunkConfig = properties.getChunk();
                var chunker = new AiKnowledgeTextChunker(chunkConfig.getMaxChars(), chunkConfig.getOverlapChars(),
                        chunkConfig.getMinChars(), chunkConfig.getMaxChunksPerDoc());
                var chunks = new AiKnowledgeDocumentParser(chunker, chunkConfig.getMaxChunksPerDataset())
                        .parse(document.getFileExt(), new DigestInputStream(original, digest));
                requireOriginalUnchanged(document, digest);
                // 解析成功后才清理旧版本。清理范围取「普通上限」与「本次真实块数」的较大者：
                // 诗词数据集单篇可上千块，只按普通上限清理会漏掉上次残留的高序号块。
                clearIndex(store, documentId, Math.max(chunkConfig.getMaxChunksPerDoc(), chunks.size()));
                for (int start = 0; start < chunks.size(); start += properties.getSync().getBatchSize()) {
                    int end = Math.min(start + properties.getSync().getBatchSize(), chunks.size());
                    List<Document> batch = new ArrayList<>();
                    List<AiVectorDocumentDO> rows = new ArrayList<>();
                    for (var chunk : chunks.subList(start, end)) {
                        String id = chunkId(documentId, chunk.index());
                        String text = document.getTitle() + "\n" + chunk.section() + "\n" + chunk.text();
                        String hash = hash(text);
                        Map<String, Object> metadata = new LinkedHashMap<>();
                        metadata.put("sourceType", SOURCE);
                        metadata.put("kbDocId", documentId);
                        metadata.put("fileKey", document.getFileKey());
                        metadata.put("title", document.getTitle());
                        metadata.put("category", document.getCategory());
                        metadata.put("section", chunk.section());
                        metadata.put("chunkIndex", (long) chunk.index());
                        metadata.put("version", document.getDocVersion().longValue());
                        metadata.put("contentHash", hash);
                        metadata.put("embeddingModel", catalog.embeddingModel());
                        metadata.put("embeddingDimension", (long) catalog.embeddingDimension());
                        metadata.put("schemaVersion", SCHEMA_VERSION);
                        metadata.put("updatedAt", Instant.now().toString());
                        batch.add(Document.builder().id(id).text(text).metadata(metadata).build());
                        var row = new AiVectorDocumentDO();
                        row.setCollectionName(properties.getCollectionName());
                        row.setSourceType(SOURCE);
                        row.setSourceId(documentId);
                        row.setDocId(id);
                        row.setContentHash(hash);
                        row.setEmbeddingModel(catalog.embeddingModel());
                        row.setEmbeddingDimension(catalog.embeddingDimension());
                        row.setSchemaVersion(SCHEMA_VERSION);
                        rows.add(row);
                    }
                    store.store().add(batch);
                    for (var row : rows) registry.upsert(row);
                }
                // 版本变化时不把旧原件标为成功，交由后续扫描重建新版本。
                var update = new LambdaUpdateWrapper<AiKnowledgeDocumentDO>()
                        .eq(AiKnowledgeDocumentDO::getId, documentId)
                        .eq(AiKnowledgeDocumentDO::getDocVersion, document.getDocVersion())
                        .eq(AiKnowledgeDocumentDO::getEnabled, 1).eq(AiKnowledgeDocumentDO::getIsDeleted, 0)
                        .set(AiKnowledgeDocumentDO::getIndexStatus, "READY")
                        .set(AiKnowledgeDocumentDO::getChunkCount, chunks.size())
                        .set(AiKnowledgeDocumentDO::getIndexSchemaVersion, SCHEMA_VERSION)
                        .set(AiKnowledgeDocumentDO::getEmbeddingModel, catalog.embeddingModel())
                        .set(AiKnowledgeDocumentDO::getEmbeddingDimension, catalog.embeddingDimension())
                        .set(AiKnowledgeDocumentDO::getLastIndexedAt, LocalDateTime.now())
                        .set(AiKnowledgeDocumentDO::getRetryCount, 0)
                        .set(AiKnowledgeDocumentDO::getLastError, null);
                if (documents.update(null, update) != 1) {
                    // 版本已被并发修改：本次写入的块全部作废，清理范围同样取本次真实块数
                    clearIndex(store, documentId,
                            Math.max(chunkConfig.getMaxChunksPerDoc(), chunks.size()));
                    throw new BusinessException(AiErrorCode.KNOWLEDGE_INDEX_CONFLICT, "文档版本或状态已变化");
                }
                return chunks.size();
            } catch (BusinessException exception) {
                // 业务异常同样要落失败状态并累加重试次数，供定时对账再次处理。
                markFailed(document, exception);
                throw exception;
            } catch (IOException | RuntimeException exception) {
                markFailed(document, exception);
                throw new BusinessException(AiErrorCode.KNOWLEDGE_INDEX_FAILED);
            }
        }
    }

    /** 清理时先删除向量再删除登记，失败后仍可根据登记继续清理。 */
    @Override
    public void remove(long documentId) {
        try (var lease = acquire(documentId)) {
            // 清理范围优先取台账登记的真实块数：诗词数据集单篇可上千块，
            // 只按普通文档上限清理会漏掉高序号残留块；台账缺失时退回普通上限。
            var document = documents.selectActiveRecord(documentId);
            int upperBound = properties.getChunk().getMaxChunksPerDoc();
            if (document != null && document.getChunkCount() != null) {
                upperBound = Math.max(upperBound, document.getChunkCount());
            }
            clearIndex(requireStore(), documentId, upperBound);
        }
    }

    /** 使用统一文档编号生成稳定的 Milvus 主键。 */
    private String chunkId(long documentId, int index) {
        return "kb:" + documentId + ":" + index;
    }

    /**
     * 清理已登记块及可能因上次中断而未登记的块。
     *
     * <p>{@code upperBound} 决定按确定性主键补齐清理的范围。普通文档用 500 足够；
     * 诗词数据集一次可产生上千块，必须按真实块数放宽，否则上一版残留的高序号块
     * 会留在向量库里，与新版本同时被召回。</p>
     *
     * @param store 知识向量存储
     * @param documentId 文档编号
     * @param upperBound 需要兜底清理的最大块序号（不含）
     */
    private void clearIndex(KnowledgeStore store, long documentId, int upperBound) {
        var rows = registry.selectKnowledgeChunks(properties.getCollectionName(), documentId);
        var ids = new java.util.LinkedHashSet<String>();
        for (var row : rows) ids.add(row.getDocId());
        // 写入成功但登记前进程退出时，按确定性主键补齐可能残留的块。
        for (int i = 0; i < upperBound; i++) ids.add(chunkId(documentId, i));
        var all = new ArrayList<>(ids);
        store.store().delete(all);
        if (!rows.isEmpty()) registry.deleteByDocIds(properties.getCollectionName(),
                rows.stream().map(AiVectorDocumentDO::getDocId).toList());
    }

    /** 同一文档同一时刻只允许一个实例修改索引。 */
    private ScheduledTaskLock.Lease acquire(long id) {
        if (id <= 0) throw new BusinessException(AiErrorCode.KNOWLEDGE_INVALID_INPUT, "文档编号不合法");
        var lease = locks.tryAcquire("ai-knowledge-sync:" + id,
                Duration.ofSeconds(properties.getSync().getLockLeaseSeconds()));
        if (lease == null) throw new BusinessException(AiErrorCode.KNOWLEDGE_INDEX_CONFLICT);
        return lease;
    }

    /** 向量库关闭时明确失败，避免把未写入的文档标为成功。 */
    private KnowledgeStore requireStore() {
        var store = stores.getIfAvailable();
        if (store == null) throw new BusinessException(AiErrorCode.VECTOR_UNAVAILABLE, "知识向量库未启用");
        return store;
    }

    /**
     * 标记本次处理的版本失败并累加重试次数。
     *
     * <p>参数类型是 {@link Exception} 而不是 {@link RuntimeException}：解析步骤同时抛出
     * 受检的 {@link IOException} 与非受检异常，multi-catch 的公共类型是 Exception，
     * 这里只取异常类型名记录日志，不需要更窄的类型。</p>
     *
     * <p>只按 {@code doc_version} 更新，避免覆盖并发修改后的新版本状态；失败摘要只写
     * 固定文案，不把内网地址、堆栈或原件内容落到台账里。</p>
     *
     * @param document 本次处理的文档
     * @param failure 失败异常
     */
    private void markFailed(AiKnowledgeDocumentDO document, Exception failure) {
        log.warn("知识文档索引失败，documentId={}，version={}，exceptionType={}",
                document.getId(), document.getDocVersion(), failure.getClass().getSimpleName());
        updateStatus(document, "FAILED", (document.getRetryCount() == null ? 0 : document.getRetryCount()) + 1,
                "知识文档解析或索引失败");
    }

    /**
     * 核对读取到的原件摘要与台账登记一致。
     *
     * <p>解析器必须完整消费输入流后这里才能拿到最终摘要；不一致说明文件服务中的原件
     * 已被替换而台账仍指向旧版本，继续索引会让检索结果与登记信息脱节。</p>
     *
     * @param document 文档台账
     * @param digest 已完成读取的摘要器
     */
    private void requireOriginalUnchanged(AiKnowledgeDocumentDO document, MessageDigest digest) {
        String actual = HexFormat.of().formatHex(digest.digest());
        if (document.getFileSha256() == null || !document.getFileSha256().equalsIgnoreCase(actual)) {
            throw new BusinessException(AiErrorCode.KNOWLEDGE_INDEX_FAILED, "原件内容与登记摘要不一致，请重新登记文档");
        }
    }

    /** 创建 SHA-256 摘要器，JDK 保证该算法始终可用。 */
    private MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("无法计算文档摘要", exception);
        }
    }

    /** 按版本更新处理中或失败状态，避免覆盖新版本。 */
    private void updateStatus(AiKnowledgeDocumentDO document, String status, Integer retries, String error) {
        documents.update(null, new LambdaUpdateWrapper<AiKnowledgeDocumentDO>()
                .eq(AiKnowledgeDocumentDO::getId, document.getId())
                .eq(AiKnowledgeDocumentDO::getDocVersion, document.getDocVersion())
                .set(AiKnowledgeDocumentDO::getIndexStatus, status)
                .set(AiKnowledgeDocumentDO::getRetryCount, retries == null ? 0 : retries)
                .set(AiKnowledgeDocumentDO::getLastError, error));
    }

    /** 对参与向量化的文本计算摘要，供台账记录和后续重建判断。 */
    private String hash(String text) {
        var digest = newDigest();
        return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
    }
}
