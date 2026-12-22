package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiKnowledgeProperties;
import com.hbue.ordering.ai.dto.AiKnowledgeCategoryVO;
import com.hbue.ordering.ai.dto.AiKnowledgeDocumentCreateRequest;
import com.hbue.ordering.ai.dto.AiKnowledgeDocumentPageVO;
import com.hbue.ordering.ai.dto.AiKnowledgeDocumentUpdateRequest;
import com.hbue.ordering.ai.dto.AiKnowledgeDocumentVO;
import com.hbue.ordering.ai.dto.AiKnowledgeReindexResponse;
import com.hbue.ordering.ai.dto.AiKnowledgeSearchRequest;
import com.hbue.ordering.ai.dto.AiKnowledgeSearchResponse;
import com.hbue.ordering.ai.mapper.AiKnowledgeDocumentMapper;
import com.hbue.ordering.ai.model.AiKnowledgeDocumentDO;
import com.hbue.ordering.ai.service.AiKnowledgeAdminService;
import com.hbue.ordering.ai.service.AiKnowledgeDocumentService;
import com.hbue.ordering.ai.service.AiKnowledgeSearchService;
import com.hbue.ordering.ai.service.AiKnowledgeSyncService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.web.media.FileGroup;
import com.hbue.ordering.common.web.media.ManagedFileClient;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 管理端知识库编排实现。
 *
 * <p>登记与替换时先向文件服务确认「键存在、上传人是当前管理员、业务类型是知识文档、
 * 类型组是 KNOWLEDGE」，再把文件服务返回的文件名、扩展名、摘要与大小写入台账；
 * 客户端提交的文件名、摘要一律不采信。这样即使有人拿到其它业务的文件键，也无法把它
 * 登记成知识文档。</p>
 *
 * <p>删除默认保留原件，便于误删后恢复；只有明确传 {@code deleteFile=true} 时才调用
 * 文件服务的内部删除入口，且该入口只放行 KNOWLEDGE 组。批量重建按文档逐篇执行，
 * 单篇失败不影响其它文档，失败原因留在各自台账中。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@Service
public class AiKnowledgeAdminServiceImpl implements AiKnowledgeAdminService {

    /**
     * 知识文档在文件服务中的业务类型，与 file-service 的 biz-types 配置一致。
     */
    private static final String FILE_BIZ_TYPE = "AI_KNOWLEDGE_DOC";

    /**
     * 允许登记的知识原件格式，与文件服务 KNOWLEDGE 组保持一致。
     */
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("pdf", "md", "txt", "json");

    /**
     * 强制全量重建单次最多处理的文档数，避免一个请求长时间占用线程。
     */
    private static final int REINDEX_ALL_LIMIT = 50;

    private final AiKnowledgeDocumentMapper documents;
    private final AiKnowledgeDocumentService documentService;
    private final AiKnowledgeSyncService syncService;
    private final AiKnowledgeSearchService searchService;
    private final AiKnowledgeAsyncIndexer asyncIndexer;
    private final ManagedFileClient fileClient;
    private final AiKnowledgeProperties properties;

    /**
     * 创建管理端知识库服务。
     *
     * @param documents 文档台账访问
     * @param documentService 台账写入与查询
     * @param syncService 索引编排
     * @param searchService 知识检索
     * @param asyncIndexer 登记后的异步索引触发器
     * @param fileClient 文件服务内部客户端
     * @param properties 知识库配置，提供分类白名单
     */
    public AiKnowledgeAdminServiceImpl(AiKnowledgeDocumentMapper documents,
                                       AiKnowledgeDocumentService documentService,
                                       AiKnowledgeSyncService syncService,
                                       AiKnowledgeSearchService searchService,
                                       AiKnowledgeAsyncIndexer asyncIndexer,
                                       ManagedFileClient fileClient,
                                       AiKnowledgeProperties properties) {
        this.documents = documents;
        this.documentService = documentService;
        this.syncService = syncService;
        this.searchService = searchService;
        this.asyncIndexer = asyncIndexer;
        this.fileClient = fileClient;
        this.properties = properties;
    }

    /** 分类白名单与登记校验同源；名称缺失时退回编码，保证下拉至少可用。 */
    @Override
    public List<AiKnowledgeCategoryVO> categories() {
        var labels = properties.getCategoryLabels();
        List<AiKnowledgeCategoryVO> result = new ArrayList<>(properties.getCategories().size());
        for (String code : properties.getCategories()) {
            String label = labels == null ? null : labels.get(code);
            result.add(new AiKnowledgeCategoryVO(code, label == null || label.isBlank() ? code : label));
        }
        return List.copyOf(result);
    }

    /** 管理页列表，筛选值原样交给台账服务做参数绑定与长度收敛。 */
    @Override
    public AiKnowledgeDocumentPageVO page(String keyword, String category, String indexStatus,
                                          Boolean enabled, int page, int size) {
        var result = documentService.page(keyword, category, indexStatus, enabled, page, size);
        int normalizedSize = size < 1 ? 20 : Math.min(size, 100);
        List<AiKnowledgeDocumentVO> items = new ArrayList<>(result.items().size());
        for (AiKnowledgeDocumentDO document : result.items()) {
            items.add(toVO(document));
        }
        return new AiKnowledgeDocumentPageVO(items, result.total(), Math.max(1, page), normalizedSize);
    }

    /** 详情只读取未删除记录。 */
    @Override
    public AiKnowledgeDocumentVO detail(long id) {
        return toVO(documentService.requireActive(id));
    }

    /** 登记文档：原件信息全部取自文件服务返回值。 */
    @Override
    public AiKnowledgeDocumentVO create(AiKnowledgeDocumentCreateRequest request, long operator) {
        var metadata = requireKnowledgeFile(request.getFileKey(), operator);
        var created = documentService.create(request.getTitle(), request.getCategory(), metadata, operator);
        // 台账已落库，立即异步开始索引；接口不等 embedding，直接返回待索引状态。
        asyncIndexer.trigger(created.getId());
        return toVO(created);
    }

    /**
     * 修改文档：只有文件键变化时才回查新原件归属。
     *
     * <p>沿用已登记的文件键不重复向文件服务校验上传人：文档由 A 上传、之后由 B 修改
     * 标题时，B 不应因为不是上传人而被拒绝。此时文件名、摘要与大小直接取台账现值，
     * 保证与文件服务中的原件一致。</p>
     */
    @Override
    public AiKnowledgeDocumentVO update(long id, AiKnowledgeDocumentUpdateRequest request, long operator) {
        var current = documentService.requireActive(id);
        var metadata = request.getFileKey().equalsIgnoreCase(current.getFileKey())
                ? new AiKnowledgeDocumentService.Original(current.getFileKey(), current.getFileName(),
                        current.getFileExt(), current.getFileSha256(), current.getFileSize())
                : requireKnowledgeFile(request.getFileKey(), operator);
        documentService.update(id, request.getVersion(), request.getTitle(), request.getCategory(),
                metadata, operator);
        var updated = documentService.requireActive(id);
        // 只有标题、分类或原件变化才会置为 PENDING；无变化时不重复向量化。
        if ("PENDING".equals(updated.getIndexStatus())) {
            asyncIndexer.trigger(id);
        }
        return toVO(updated);
    }

    /** 启停只改状态与索引标记，向量清理与重建由台账服务和定时任务完成。 */
    @Override
    public AiKnowledgeDocumentVO updateEnabled(long id, boolean enabled, long operator) {
        documentService.setEnabled(id, enabled, operator);
        if (enabled) {
            // 重新启用会把状态置为 PENDING，立即补建向量，不必等下一轮定时扫描。
            asyncIndexer.trigger(id);
        }
        return toVO(documentService.requireActive(id));
    }

    /** 先逻辑删除台账，再按需删除原件；台账删除后搜索立即不再返回该文档。 */
    @Override
    public void delete(long id, boolean deleteFile, long operator) {
        var document = documentService.requireActive(id);
        documentService.delete(id, operator);
        if (!deleteFile) {
            return;
        }
        try {
            fileClient.deleteKnowledgeFile(document.getFileKey());
        } catch (BusinessException exception) {
            // 台账已删除，但原件删除失败必须让管理员知道，否则会以为文件已经清理。
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "文档已删除，但原件删除失败，请稍后重试");
        }
    }

    /** 单篇手动重建，受单文档租约保护，并发请求返回 409。 */
    @Override
    public AiKnowledgeReindexResponse reindex(long id) {
        int chunks = syncService.rebuild(id);
        return new AiKnowledgeReindexResponse(1, 1, 0, chunks);
    }

    /**
     * 批量重建。
     *
     * <p>{@code force=false} 复用定时对账的扫描条件（待处理、失败未超限、模型或结构
     * 过期），适合更换模型后按需补建；{@code force=true} 读取全部启用文档逐个重建，
     * 用于切集合或怀疑索引损坏时的兜底，单次上限由 {@link #REINDEX_ALL_LIMIT} 控制。</p>
     */
    @Override
    public AiKnowledgeReindexResponse reindexAll(boolean force) {
        if (!force) {
            var result = syncService.syncPending();
            return new AiKnowledgeReindexResponse(result.attempted(), result.succeeded(),
                    result.failed(), result.chunks());
        }
        int attempted = 0;
        int succeeded = 0;
        int failed = 0;
        int chunks = 0;
        for (var document : documents.selectEnabled(REINDEX_ALL_LIMIT)) {
            attempted++;
            try {
                chunks += syncService.rebuild(document.getId());
                succeeded++;
            } catch (RuntimeException exception) {
                // 单篇失败继续处理下一篇，失败摘要已写入台账。
                failed++;
            }
        }
        return new AiKnowledgeReindexResponse(attempted, succeeded, failed, chunks);
    }

    /** 检索只透传查询参数，向量库未启用或检索异常转换成稳定的 AI 错误码。 */
    @Override
    public AiKnowledgeSearchResponse search(AiKnowledgeSearchRequest request) {
        if (!searchService.isAvailable()) {
            throw new BusinessException(AiErrorCode.VECTOR_UNAVAILABLE, "知识向量库未启用");
        }
        try {
            var hits = searchService.search(request.getQuery(), request.getTopK(),
                    request.getMinSimilarity(), request.getCategory());
            return new AiKnowledgeSearchResponse(request.getQuery(), hits);
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(AiErrorCode.KNOWLEDGE_INVALID_INPUT,
                    exception.getMessage() == null ? "知识库检索参数不合法" : exception.getMessage());
        } catch (BusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new BusinessException(AiErrorCode.VECTOR_UNAVAILABLE);
        }
    }

    /**
     * 回查知识原件并把文件服务元数据转换为台账原件信息。
     *
     * @param fileKey 文件键
     * @param operator 操作人编号
     * @return 已校验的原件元数据
     */
    private AiKnowledgeDocumentService.Original requireKnowledgeFile(String fileKey, long operator) {
        var metadata = fileClient.requireMetadata(fileKey, operator, FILE_BIZ_TYPE, null, FileGroup.KNOWLEDGE);
        String extension = metadata.extension() == null ? "" : metadata.extension().toLowerCase(java.util.Locale.ROOT);
        if (!ALLOWED_EXTENSIONS.contains(extension)) {
            throw new BusinessException(AiErrorCode.KNOWLEDGE_INVALID_INPUT, "仅支持 PDF、Markdown、TXT 或 JSON 文档");
        }
        if (metadata.fileName() == null || metadata.fileName().isBlank()
                || metadata.sha256() == null || metadata.sha256().length() != 64 || metadata.size() <= 0) {
            // 文件服务契约缺字段时不能写台账：缺失的摘要会让后续原件一致性校验失效。
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "无法确认文件信息，请稍后重试");
        }
        return new AiKnowledgeDocumentService.Original(metadata.fileKey(), metadata.fileName(),
                extension, metadata.sha256(), metadata.size());
    }

    /**
     * 将台账记录转换为管理端视图。
     *
     * @param document 台账记录
     * @return 管理端视图
     */
    private AiKnowledgeDocumentVO toVO(AiKnowledgeDocumentDO document) {
        return new AiKnowledgeDocumentVO(document.getId(), document.getTitle(), document.getCategory(),
                document.getFileKey(), document.getFileName(), document.getFileExt(), document.getFileSize(),
                document.getDocVersion(), Integer.valueOf(1).equals(document.getEnabled()),
                document.getIndexStatus(), document.getIndexProgress(), document.getChunkCount(),
                document.getChunkTotal(), document.getIndexSchemaVersion(),
                document.getEmbeddingModel(), document.getEmbeddingDimension(), document.getLastError(),
                document.getLastIndexedAt(), document.getRetryCount(), document.getCreatedAt(),
                document.getUpdatedAt());
    }
}
