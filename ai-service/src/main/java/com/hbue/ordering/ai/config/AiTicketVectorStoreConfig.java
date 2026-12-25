package com.hbue.ordering.ai.config;

import com.hbue.ordering.ai.service.AiModelCatalog;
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
 * S6 工单独立 Milvus 集合配置。
 *
 * <p>用包装记录 {@link TicketStore} 隔离 Spring 按类型注入的菜单 VectorStore，
 * 与知识库的 {@code KnowledgeStore} 互不串用。工单原文含投诉内容，必须与菜品公共索引
 * 和规则知识库物理隔离；启动时强制校验集合名不与菜单、知识库集合重名。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Configuration
@ConditionalOnProperty(prefix = "spring.ai.vectorstore", name = "type", havingValue = "milvus")
public class AiTicketVectorStoreConfig {

    /**
     * 构建工单专用向量存储 Bean。
     *
     * @param client             已配置的 Milvus 客户端
     * @param embeddingModel     当前向量模型（与菜单/知识库同一 embedding 模型，但集合不同）
     * @param properties         工单向量配置
     * @param knowledgeProperties 知识库配置，用于交叉校验集合名不冲突
     * @param catalog            菜单向量模型与集合解析器
     * @return 工单向量存储包装器
     */
    @Bean
    @ConditionalOnProperty(prefix = "ai.ticket", name = "enabled", havingValue = "true")
    public TicketStore ticketStore(MilvusServiceClient client, EmbeddingModel embeddingModel,
                                   AiTicketProperties properties,
                                   AiKnowledgeProperties knowledgeProperties,
                                   AiModelCatalog catalog) {
        String collection = properties.getCollectionName();
        if (collection.equals(catalog.collectionName())) {
            throw new IllegalArgumentException("工单向量集合不能与菜单集合相同");
        }
        if (knowledgeProperties.isEnabled() && collection.equals(knowledgeProperties.getCollectionName())) {
            throw new IllegalArgumentException("工单向量集合不能与知识库集合相同");
        }
        var store = MilvusVectorStore.builder(client, embeddingModel)
                .collectionName(collection)
                .embeddingDimension(catalog.embeddingDimension())
                .indexType(IndexType.HNSW)
                .metricType(MetricType.COSINE)
                .indexParameters("{\"M\":16,\"efConstruction\":200}")
                .initializeSchema(true)
                .build();
        return new TicketStore(store);
    }

    /**
     * 工单向量存储包装类型，避免 Spring 把多个 VectorStore 自动注入到菜单检索构造器。
     *
     * @param store 工单集合对应的 Milvus 向量存储
     */
    public record TicketStore(MilvusVectorStore store) implements InitializingBean {
        @Override
        public void afterPropertiesSet() throws Exception {
            store.afterPropertiesSet();
        }
    }
}
