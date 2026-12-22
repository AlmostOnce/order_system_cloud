package com.hbue.ordering.ai.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.hbue.ordering.ai.config.AiKnowledgeProperties;
import com.hbue.ordering.ai.mapper.AiKnowledgeDocumentMapper;
import com.hbue.ordering.ai.model.AiKnowledgeDocumentDO;
import com.hbue.ordering.ai.service.AiKnowledgeDocumentService;
import com.hbue.ordering.ai.service.AiKnowledgeIndexService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Objects;

/** 知识文档版本与启停管理。向量清理失败时保留停用状态，检索不再返回该文档。 */
@Service
public class AiKnowledgeDocumentServiceImpl implements AiKnowledgeDocumentService {

    /** 管理页允许的最大每页条数，避免一次读取过多台账拖慢列表。 */
    private static final int MAX_PAGE_SIZE = 100;

    private final AiKnowledgeDocumentMapper documents;
    private final AiKnowledgeIndexService index;
    private final AiKnowledgeProperties properties;

    /**
     * 创建台账服务。
     * @param documents 文档台账
     * @param index 向量清理服务
     * @param properties 知识库配置，提供分类白名单
     */
    public AiKnowledgeDocumentServiceImpl(AiKnowledgeDocumentMapper documents, AiKnowledgeIndexService index,
                                          AiKnowledgeProperties properties) {
        this.documents = documents;
        this.index = index;
        this.properties = properties;
    }

    /** 创建待处理记录，唯一文件键由数据库约束避免重复登记。 */
    @Override
    public AiKnowledgeDocumentDO create(String title, String category, Original original, long operator) {
        validate(title, category, original, operator);
        var row = new AiKnowledgeDocumentDO();
        row.setTitle(title.strip());
        // 分类统一小写落库：白名单校验忽略大小写，但存储与检索过滤必须完全一致
        row.setCategory(normalizeCategory(category));
        applyOriginal(row, original);
        row.setDocVersion(1);
        row.setEnabled(1);
        row.setIndexStatus("PENDING");
        row.setChunkCount(0);
        row.setRetryCount(0);
        row.setCreatedBy(operator);
        row.setUpdatedBy(operator);
        row.setIsDeleted(0);
        try {
            documents.insert(row);
        } catch (DuplicateKeyException exception) {
            // 唯一键是 file_key：同一原件重复登记时给出可操作提示，而不是 500。
            throw new BusinessException(AiErrorCode.KNOWLEDGE_INVALID_INPUT, "该文件已登记为知识文档");
        }
        return row;
    }

    /** 按版本条件更新，避免并发替换覆盖其他管理员的修改。 */
    @Override
    public void update(long id, int version, String title, String category, Original original, long operator) {
        validate(title, category, original, operator);
        var current = requireActive(id);
        if (!Objects.equals(current.getDocVersion(), version)) {
            throw new BusinessException(AiErrorCode.KNOWLEDGE_INDEX_CONFLICT, "知识文档版本已变化，请刷新后重试");
        }
        boolean changed = !Objects.equals(current.getTitle(), title.strip())
                || !Objects.equals(current.getCategory(), normalizeCategory(category))
                || !Objects.equals(current.getFileKey(), original.fileKey())
                || !Objects.equals(current.getFileSha256(), original.sha256());
        var update = new LambdaUpdateWrapper<AiKnowledgeDocumentDO>()
                .eq(AiKnowledgeDocumentDO::getId, id).eq(AiKnowledgeDocumentDO::getDocVersion, version)
                .eq(AiKnowledgeDocumentDO::getIsDeleted, 0)
                .set(AiKnowledgeDocumentDO::getTitle, title.strip())
                .set(AiKnowledgeDocumentDO::getCategory, normalizeCategory(category))
                .set(AiKnowledgeDocumentDO::getFileKey, original.fileKey())
                .set(AiKnowledgeDocumentDO::getFileName, original.fileName())
                .set(AiKnowledgeDocumentDO::getFileExt, original.extension().toLowerCase(Locale.ROOT))
                .set(AiKnowledgeDocumentDO::getFileSha256, original.sha256())
                .set(AiKnowledgeDocumentDO::getFileSize, original.size())
                .set(AiKnowledgeDocumentDO::getUpdatedBy, operator);
        if (changed) {
            // 搜索会过滤非 READY 和旧版本片段，直到新版本索引完成。
            update.set(AiKnowledgeDocumentDO::getDocVersion, Math.addExact(version, 1))
                    .set(AiKnowledgeDocumentDO::getIndexStatus, "PENDING")
                    .set(AiKnowledgeDocumentDO::getIndexProgress, 0)
                    .set(AiKnowledgeDocumentDO::getChunkCount, 0)
                    .set(AiKnowledgeDocumentDO::getChunkTotal, 0)
                    .set(AiKnowledgeDocumentDO::getRetryCount, 0).set(AiKnowledgeDocumentDO::getLastError, null);
        }
        try {
            if (documents.update(null, update) != 1) {
                throw new BusinessException(AiErrorCode.KNOWLEDGE_INDEX_CONFLICT, "知识文档版本已变化");
            }
        } catch (DuplicateKeyException exception) {
            // 替换成另一篇文档已登记的文件时，唯一键冲突按参数错误返回。
            throw new BusinessException(AiErrorCode.KNOWLEDGE_INVALID_INPUT, "该文件已被其它知识文档使用");
        }
    }

    /** 先更新可见状态，再清理向量，清理失败可重复执行停用。 */
    @Override
    public void setEnabled(long id, boolean enabled, long operator) {
        var row = requireActive(id);
        if (operator <= 0) throw new BusinessException(AiErrorCode.KNOWLEDGE_INVALID_INPUT, "操作人编号不合法");
        var update = new LambdaUpdateWrapper<AiKnowledgeDocumentDO>()
                .eq(AiKnowledgeDocumentDO::getId, id).eq(AiKnowledgeDocumentDO::getIsDeleted, 0)
                .eq(AiKnowledgeDocumentDO::getDocVersion, row.getDocVersion())
                .set(AiKnowledgeDocumentDO::getEnabled, enabled ? 1 : 0)
                .set(AiKnowledgeDocumentDO::getUpdatedBy, operator);
        if (enabled) {
            // 重新启用必须重建：停用时向量已清理，旧块不可再被检索命中。
            update.set(AiKnowledgeDocumentDO::getIndexStatus, "PENDING")
                    .set(AiKnowledgeDocumentDO::getIndexProgress, 0)
                    .set(AiKnowledgeDocumentDO::getChunkCount, 0)
                    .set(AiKnowledgeDocumentDO::getChunkTotal, 0)
                    .set(AiKnowledgeDocumentDO::getRetryCount, 0).set(AiKnowledgeDocumentDO::getLastError, null);
        }
        if (documents.update(null, update) != 1) {
            throw new BusinessException(AiErrorCode.KNOWLEDGE_INDEX_CONFLICT, "知识文档版本已变化");
        }
        if (!enabled) {
            removeIndexQuietly(id);
            clearCount(id);
        }
    }

    /** 逻辑删除后搜索立即排除该文档，向量清理失败时保留登记供补偿。 */
    @Override
    public void delete(long id, long operator) {
        var row = requireActive(id);
        if (operator <= 0) throw new BusinessException(AiErrorCode.KNOWLEDGE_INVALID_INPUT, "操作人编号不合法");
        int changed = documents.update(null, new LambdaUpdateWrapper<AiKnowledgeDocumentDO>()
                .eq(AiKnowledgeDocumentDO::getId, id).eq(AiKnowledgeDocumentDO::getDocVersion, row.getDocVersion())
                .eq(AiKnowledgeDocumentDO::getIsDeleted, 0)
                .set(AiKnowledgeDocumentDO::getIsDeleted, 1).set(AiKnowledgeDocumentDO::getEnabled, 0)
                .set(AiKnowledgeDocumentDO::getUpdatedBy, operator));
        if (changed != 1) {
            throw new BusinessException(AiErrorCode.KNOWLEDGE_INDEX_CONFLICT, "知识文档版本已变化");
        }
        removeIndexQuietly(id);
        clearCount(id);
    }

    /** 管理页分页查询：页码与条数在服务端收敛，避免一次拉取全部台账。 */
    @Override
    public Page page(String keyword, String category, String indexStatus, Boolean enabled, int page, int size) {
        int normalizedPage = Math.max(1, page);
        int normalizedSize = size < 1 ? 20 : Math.min(size, MAX_PAGE_SIZE);
        String normalizedKeyword = normalize(keyword);
        String normalizedCategory = normalize(category);
        String normalizedStatus = normalize(indexStatus);
        Integer enabledFlag = enabled == null ? null : (enabled ? 1 : 0);
        long total = documents.countPage(normalizedKeyword, normalizedCategory, normalizedStatus, enabledFlag);
        if (total == 0) {
            return new Page(java.util.List.of(), 0);
        }
        int offset = (normalizedPage - 1) * normalizedSize;
        return new Page(documents.selectPage(normalizedKeyword, normalizedCategory, normalizedStatus, enabledFlag,
                offset, normalizedSize), total);
    }

    /** 详情与后续写操作统一走未删除校验，不存在时返回可识别的 404。 */
    @Override
    public AiKnowledgeDocumentDO requireActive(long id) {
        if (id <= 0) throw new BusinessException(AiErrorCode.KNOWLEDGE_INVALID_INPUT, "文档编号不合法");
        var row = documents.selectActiveRecord(id);
        if (row == null) throw new BusinessException(AiErrorCode.KNOWLEDGE_DOC_NOT_FOUND);
        return row;
    }

    /**
     * 清理向量；知识库关闭时不把它当作停用失败。
     *
     * <p>知识功能可以通过配置整体关闭，此时没有集合可清理，但台账状态仍需落停用。
     * 重新启用时会先置 PENDING 并重建，重建第一步就是清理旧块，因此这里跳过清理
     * 不会留下可检索的陈旧向量。</p>
     *
     * @param id 文档编号
     */
    private void removeIndexQuietly(long id) {
        try {
            index.remove(id);
        } catch (BusinessException exception) {
            // 按错误码而不是异常类型判断：只有「向量库未启用」可以跳过，其它清理失败必须上抛。
            if (!AiErrorCode.VECTOR_UNAVAILABLE.code().equals(exception.getErrorCode().code())) {
                throw exception;
            }
        }
    }

    /** 清理成功后更新块数，保留文档原件与历史版本信息。 */
    private void clearCount(long id) {
        documents.update(null, new LambdaUpdateWrapper<AiKnowledgeDocumentDO>()
                .eq(AiKnowledgeDocumentDO::getId, id).eq(AiKnowledgeDocumentDO::getEnabled, 0)
                .set(AiKnowledgeDocumentDO::getChunkCount, 0)
                .set(AiKnowledgeDocumentDO::getChunkTotal, 0)
                .set(AiKnowledgeDocumentDO::getIndexProgress, 0));
    }

    /** 将已取得的原件元数据写入台账。 */
    private void applyOriginal(AiKnowledgeDocumentDO row, Original original) {
        row.setFileKey(original.fileKey());
        row.setFileName(original.fileName());
        row.setFileExt(original.extension().toLowerCase(Locale.ROOT));
        row.setFileSha256(original.sha256());
        row.setFileSize(original.size());
    }

    /** 去掉首尾空白，空串按未填写处理。 */
    private String normalize(String value) {
        if (value == null || value.isBlank()) return null;
        return value.strip();
    }

    /** 校验台账字段与数据库长度一致，原件元数据由调用方提供。 */
    /**
     * 归一化分类编码：去首尾空白并转小写。
     *
     * <p>白名单校验忽略大小写，但落库值与检索过滤值必须完全一致，
     * 因此统一转小写存储；为 null 时原样返回，交给校验报错。</p>
     *
     * @param category 原始分类
     * @return 归一化后的分类
     */
    private String normalizeCategory(String category) {
        return category == null ? null : category.strip().toLowerCase(Locale.ROOT);
    }

    private void validate(String title, String category, Original original, long operator) {
        // 分类必须命中白名单：检索按分类精确过滤，放任自由填写会让同一类文档各写一种，
        // 之后任何一次分类过滤都只能命中其中一部分。
        boolean categoryAllowed = category != null && properties.getCategories().stream()
                .anyMatch(item -> item != null && item.strip().equalsIgnoreCase(category.strip()));
        if (title == null || title.isBlank() || title.strip().length() > 200
                || !categoryAllowed
                || category == null || category.isBlank() || category.strip().length() > 64
                || original == null || original.fileKey() == null || original.fileKey().length() != 32
                || original.fileName() == null || original.fileName().isBlank() || original.fileName().length() > 255
                || original.extension() == null || !java.util.Set.of("pdf", "md", "txt", "json")
                    .contains(original.extension().toLowerCase(Locale.ROOT))
                || original.sha256() == null || original.sha256().length() != 64
                || original.size() <= 0 || operator <= 0) {
            throw new BusinessException(AiErrorCode.KNOWLEDGE_INVALID_INPUT);
        }
    }
}
