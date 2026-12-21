package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiKnowledgeProperties;
import com.hbue.ordering.ai.mapper.AiKnowledgeDocumentMapper;
import com.hbue.ordering.ai.model.AiKnowledgeDocumentDO;
import com.hbue.ordering.ai.service.AiKnowledgeIndexService;
import com.hbue.ordering.ai.service.AiKnowledgeSyncService;
import com.hbue.ordering.ai.service.AiModelCatalog;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.web.media.ManagedFileClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 知识索引编排实现。
 *
 * <p>处理顺序固定为「读台账 → 开原件流 → 交给索引服务 → 关闭流」：原件流由本服务
 * 打开并在 finally 中关闭，索引服务只负责解析与写向量，不持有跨请求资源。索引服务
 * 内部先解析成功再清理旧版本，因此拉取失败时旧索引仍然可用。</p>
 *
 * <p>定时扫描把「待处理/失败未超限」与「模型或结构过期」合并为一次处理：同一篇文档
 * 只重建一次，避免两条查询各跑一遍 embedding。每轮处理的文档数有上限，保证全局
 * 调度租约到期前能完成，租约不自动续期。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@Service
public class AiKnowledgeSyncServiceImpl implements AiKnowledgeSyncService {

    /**
     * 日志只记录文档编号、状态与异常类型，不写入原件正文或内网地址。
     */
    private static final Logger log = LoggerFactory.getLogger(AiKnowledgeSyncServiceImpl.class);

    /**
     * 每轮定时扫描最多处理的文档数。
     *
     * <p>单篇文档最多几百个块，embedding 是主要耗时；限制轮次规模可以让全局租约在
     * 到期前释放，剩余文档由下一轮继续处理，比一次跑完更可控。</p>
     */
    private static final int SCAN_LIMIT = 10;

    private final AiKnowledgeDocumentMapper documents;
    private final AiKnowledgeIndexService index;
    private final ManagedFileClient fileClient;
    private final AiKnowledgeProperties properties;
    private final AiModelCatalog catalog;

    /**
     * 创建知识索引编排服务。
     *
     * @param documents 文档台账
     * @param index 索引服务
     * @param fileClient 文件服务内部客户端
     * @param properties 知识库配置
     * @param catalog 当前向量模型与维度
     */
    public AiKnowledgeSyncServiceImpl(AiKnowledgeDocumentMapper documents, AiKnowledgeIndexService index,
                                      ManagedFileClient fileClient, AiKnowledgeProperties properties,
                                      AiModelCatalog catalog) {
        this.documents = documents;
        this.index = index;
        this.fileClient = fileClient;
        this.properties = properties;
        this.catalog = catalog;
    }

    /** 拉取原件并重建，文件键只从台账读取，不接受调用方传入。 */
    @Override
    public int rebuild(long documentId) {
        var document = documents.selectActiveRecord(documentId);
        if (document == null) {
            throw new BusinessException(AiErrorCode.KNOWLEDGE_DOC_NOT_FOUND);
        }
        if (!Integer.valueOf(1).equals(document.getEnabled())) {
            // 停用文档不应消耗 embedding；重新启用会置 PENDING 并自动重建。
            throw new BusinessException(AiErrorCode.KNOWLEDGE_INDEX_CONFLICT, "知识文档已停用，请先启用");
        }
        try (InputStream content = fileClient.openContent(document.getFileKey())) {
            return index.rebuild(documentId, content);
        } catch (BusinessException exception) {
            throw exception;
        } catch (IOException exception) {
            // 关闭流失败不影响已完成的索引结果，但仍按失败上抛，避免掩盖底层存储问题。
            throw new BusinessException(AiErrorCode.KNOWLEDGE_INDEX_FAILED, "读取知识原件失败，请稍后重试");
        }
    }

    /** 合并两类扫描结果后逐篇重建，单篇失败不阻断同批其它文档。 */
    @Override
    public SyncResult syncPending() {
        if (!properties.isEnabled()) {
            // 知识功能整体关闭时不访问文件服务与向量库。
            return new SyncResult(0, 0, 0, 0);
        }
        Map<Long, AiKnowledgeDocumentDO> targets = new LinkedHashMap<>();
        for (var document : documents.selectPending(properties.getSync().getMaxRetries(), SCAN_LIMIT)) {
            targets.put(document.getId(), document);
        }
        for (var document : documents.selectStale(AiKnowledgeIndexService.SCHEMA_VERSION,
                catalog.embeddingModel(), catalog.embeddingDimension(), SCAN_LIMIT)) {
            targets.putIfAbsent(document.getId(), document);
        }
        int succeeded = 0;
        int failed = 0;
        int chunks = 0;
        for (var document : targets.values()) {
            try {
                chunks += rebuild(document.getId());
                succeeded++;
            } catch (RuntimeException exception) {
                // 失败状态已由索引服务写入台账，这里只统计并记录可定位的摘要。
                failed++;
                log.warn("定时重建知识文档失败，documentId={}，exceptionType={}",
                        document.getId(), exception.getClass().getSimpleName());
            }
        }
        return new SyncResult(targets.size(), succeeded, failed, chunks);
    }
}
