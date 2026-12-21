package com.hbue.ordering.ai.config;

import io.milvus.client.MilvusServiceClient;
import io.milvus.param.IndexType;
import io.milvus.param.MetricType;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.milvus.MilvusVectorStore;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 为知识库创建独立集合。包装类型避免干扰菜单 VectorStore 的自动装配。
 * 使用与菜单相同的向量模型和维度，集合名称独立配置。
 */
@Configuration
@ConditionalOnProperty(prefix = "spring.ai.vectorstore", name = "type", havingValue = "milvus")
public class AiKnowledgeVectorStoreConfig {
    /**
     * 初始化知识库集合，关闭知识功能时不创建。
     * @param client 已配置的 Milvus 客户端
     * @param embeddingModel 当前向量模型
     * @param properties 知识库配置
     * @param catalog 向量维度与集合配置解析器
     * @return 独立的知识库向量存储
     */
    @Bean
    @ConditionalOnProperty(prefix = "ai.knowledge", name = "enabled", havingValue = "true")
    public KnowledgeStore knowledgeStore(MilvusServiceClient client, EmbeddingModel embeddingModel,
                                         AiKnowledgeProperties properties,
                                         com.hbue.ordering.ai.service.AiModelCatalog catalog) {
        if (properties.getCollectionName().equals(catalog.collectionName())) {
            throw new IllegalArgumentException("知识库集合不能与菜单集合相同");
        }
        var store = MilvusVectorStore.builder(client, embeddingModel)
                .collectionName(properties.getCollectionName())
                .embeddingDimension(catalog.embeddingDimension())
                .indexType(IndexType.HNSW)
                .metricType(MetricType.COSINE)
                .indexParameters("{\"M\":16,\"efConstruction\":200}")
                .initializeSchema(true)
                .build();
        return new KnowledgeStore(store);
    }

    /**
     * 包装存储以隔离 Spring 的菜单向量库注入。初始化时建立知识集合结构。
     * @param store 知识集合对应的向量存储
     */
    public record KnowledgeStore(MilvusVectorStore store) implements InitializingBean {
        @Override
        public void afterPropertiesSet() throws Exception {
            store.afterPropertiesSet();
        }
    }
}
