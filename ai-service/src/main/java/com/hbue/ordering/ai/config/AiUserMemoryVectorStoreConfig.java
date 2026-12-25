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
 * L3 长期偏好记忆独立 Milvus 集合配置。
 *
 * <p>长期记忆属于强个人数据，必须与菜品公共索引、规则知识库、工单原文集合物理隔离；
 * 即使召回过滤条件写错，独立集合也提供第二道隔离。用包装记录 {@link UserMemoryStore}
 * 隔离 Spring 按类型注入的菜单 VectorStore，并强制校验集合名不与其它集合重名。</p>
 *
 * <p>与工单集合不同，本 Bean 只按 {@code spring.ai.vectorstore.type=milvus} 条件装配，
 * 不跟随功能开关关闭而销毁：功能关闭后用户仍需要能清理历史遗留的记忆向量（清空、
 * 注销删除），写入与召回是否开放由 {@code ai.memory.long-term.enabled} 与白名单在
 * 服务层控制。</p>
 *
 * @author order-system
 * @date 2026-12-25
 */
@Configuration
@ConditionalOnProperty(prefix = "spring.ai.vectorstore", name = "type", havingValue = "milvus")
public class AiUserMemoryVectorStoreConfig {

    /**
     * 构建长期记忆专用向量存储 Bean。
     *
     * @param client              已配置的 Milvus 客户端
     * @param embeddingModel      当前固定向量模型（与菜单/知识库同一模型，但集合独立）
     * @param properties          业务配置，读取长期记忆集合名
     * @param knowledgeProperties 知识库配置，用于交叉校验集合名不冲突
     * @param ticketProperties    工单配置，用于交叉校验集合名不冲突
     * @param catalog             菜单向量模型与集合解析器
     * @return 长期记忆向量存储包装器
     */
    @Bean
    public UserMemoryStore userMemoryStore(MilvusServiceClient client, EmbeddingModel embeddingModel,
                                           AiProperties properties,
                                           AiKnowledgeProperties knowledgeProperties,
                                           AiTicketProperties ticketProperties,
                                           AiModelCatalog catalog) {
        String collection = properties.getMemory().getLongTerm().getCollectionName();
        if (collection.equals(catalog.collectionName())) {
            throw new IllegalArgumentException("长期记忆向量集合不能与菜单集合相同");
        }
        if (knowledgeProperties.isEnabled() && collection.equals(knowledgeProperties.getCollectionName())) {
            throw new IllegalArgumentException("长期记忆向量集合不能与知识库集合相同");
        }
        if (ticketProperties.isEnabled() && collection.equals(ticketProperties.getCollectionName())) {
            throw new IllegalArgumentException("长期记忆向量集合不能与工单集合相同");
        }
        var store = MilvusVectorStore.builder(client, embeddingModel)
                .collectionName(collection)
                .embeddingDimension(catalog.embeddingDimension())
                .indexType(IndexType.HNSW)
                .metricType(MetricType.COSINE)
                .indexParameters("{\"M\":16,\"efConstruction\":200}")
                .initializeSchema(true)
                .build();
        return new UserMemoryStore(store);
    }

    /**
     * 长期记忆向量存储包装类型，避免 Spring 把多个 VectorStore 自动注入到菜单检索构造器。
     *
     * @param store 长期记忆集合对应的 Milvus 向量存储
     */
    public record UserMemoryStore(MilvusVectorStore store) implements InitializingBean {
        @Override
        public void afterPropertiesSet() throws Exception {
            store.afterPropertiesSet();
        }
    }
}
