package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiKnowledgeProperties;
import com.hbue.ordering.ai.config.AiKnowledgeVectorStoreConfig.KnowledgeStore;
import com.hbue.ordering.ai.dto.AiKnowledgeSearchHit;
import com.hbue.ordering.ai.mapper.AiKnowledgeDocumentMapper;
import com.hbue.ordering.ai.model.AiKnowledgeDocumentDO;
import com.hbue.ordering.ai.service.AiKnowledgeSearchService;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 从独立知识集合召回片段，并核对台账状态以排除已停用或过期版本。 */
@Service
public class AiKnowledgeSearchServiceImpl implements AiKnowledgeSearchService {
    private final ObjectProvider<KnowledgeStore> stores;
    private final AiKnowledgeDocumentMapper documents;
    private final AiKnowledgeProperties properties;

    /**
     * 创建知识检索服务。
     * @param stores 知识集合存储
     * @param documents 文档台账
     * @param properties 检索默认值与上限
     */
    public AiKnowledgeSearchServiceImpl(ObjectProvider<KnowledgeStore> stores,
                                        AiKnowledgeDocumentMapper documents, AiKnowledgeProperties properties) {
        this.stores = stores;
        this.documents = documents;
        this.properties = properties;
    }

    /** 未启用时不访问向量库。 */
    @Override
    public boolean isAvailable() {
        return properties.isEnabled() && stores.getIfAvailable() != null;
    }

    /** 召回候选后核对文档版本，索引尚未完成时不返回旧规则。 */
    @Override
    public List<AiKnowledgeSearchHit> search(String query, Integer topK, Double minSimilarity, String category) {
        if (query == null || query.isBlank()) throw new IllegalArgumentException("查询内容不能为空");
        int limit = topK == null ? properties.getSearch().getDefaultTopK() : topK;
        double threshold = minSimilarity == null ? properties.getSearch().getMinSimilarity() : minSimilarity;
        if (limit < 1 || limit > properties.getSearch().getMaxTopK() || !Double.isFinite(threshold)
                || threshold < 0 || threshold > 1) throw new IllegalArgumentException("检索参数不合法");
        var store = stores.getIfAvailable();
        if (store == null) throw new IllegalStateException("知识向量库未启用");
        var filters = new FilterExpressionBuilder();
        var condition = filters.eq("sourceType", "knowledge_chunk");
        if (category != null && !category.isBlank()) {
            condition = filters.and(condition, filters.eq("category", category.strip()));
        }
        var request = SearchRequest.builder().query(query.strip()).topK(limit)
                .similarityThreshold(threshold).filterExpression(condition.build()).build();
        var hits = store.store().similaritySearch(request);
        if (hits == null || hits.isEmpty()) return List.of();
        List<AiKnowledgeSearchHit> result = new ArrayList<>();
        Map<Long, AiKnowledgeDocumentDO> loaded = new HashMap<>();
        for (var hit : hits) {
            var meta = hit.getMetadata();
            if (meta == null || !(meta.get("kbDocId") instanceof Number id)
                    || !(meta.get("version") instanceof Number version)
                    || !(meta.get("chunkIndex") instanceof Number index)) continue;
            long documentId = id.longValue();
            // 同篇多个块共用一次台账查询，避免每个片段都访问数据库。
            if (!loaded.containsKey(documentId)) loaded.put(documentId, documents.selectActiveRecord(documentId));
            var document = loaded.get(documentId);
            if (document == null || !Integer.valueOf(1).equals(document.getEnabled())
                    || !"READY".equals(document.getIndexStatus()) || document.getDocVersion() == null
                    || document.getDocVersion().longValue() != version.longValue()) continue;
            String text = hit.getText() == null ? "" : hit.getText();
            result.add(new AiKnowledgeSearchHit(documentId, document.getFileKey(), document.getTitle(),
                    document.getCategory(), string(meta.get("section")), index.intValue(), text,
                    string(meta.get("updatedAt")), hit.getScore()));
        }
        return List.copyOf(result);
    }

    /** 将可选元数据转换为展示字符串。 */
    private String string(Object value) {
        return value == null ? "" : value.toString();
    }
}
