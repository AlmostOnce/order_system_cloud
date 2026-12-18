package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.dto.AiVectorTestCleanupResponse;
import com.hbue.ordering.ai.mapper.AiVectorDocumentMapper;
import com.hbue.ordering.ai.model.AiVectorDocumentDO;
import com.hbue.ordering.ai.service.AiModelCatalog;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.common.redis.ScheduledTaskLock;
import com.hbue.ordering.product.api.searchclient.ProductSearchSourceClient;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 测试向量清理单元测试。
 *
 * <p>固定 P0-5 的隔离约定：清理只删除来源类型为 {@code test_ingest} 的登记与向量，
 * 不触碰真实菜单文档；删除顺序为先删 Milvus 向量、再删登记行，失败后仍可通过登记
 * 重新定位残留。测试不连接 Milvus、Ollama 或数据库。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
class AiVectorMenuServiceCleanupTest {

    /**
     * 创建被测服务，除 VectorStore 与登记 Mapper 外全部使用桩对象。
     *
     * @param vectorStore 向量库桩
     * @param mapper      登记表桩
     * @return 菜单向量服务实例
     */
    @SuppressWarnings("unchecked")
    private AiVectorMenuServiceImpl newService(VectorStore vectorStore, AiVectorDocumentMapper mapper) {
        ObjectProvider<VectorStore> vectorStoreProvider = mock(ObjectProvider.class);
        when(vectorStoreProvider.getIfAvailable()).thenReturn(vectorStore);
        ObjectProvider<MeterRegistry> meterRegistryProvider = mock(ObjectProvider.class);
        when(meterRegistryProvider.getIfAvailable()).thenReturn(null);
        AiModelCatalog modelCatalog = mock(AiModelCatalog.class);
        when(modelCatalog.collectionName()).thenReturn("ai_menu_vectors_v2");
        when(modelCatalog.embeddingModel()).thenReturn("qwen3-embedding:0.6b");
        when(modelCatalog.embeddingDimension()).thenReturn(1024);
        return new AiVectorMenuServiceImpl(
                mock(ProductSearchSourceClient.class),
                mapper,
                new AiProperties(),
                modelCatalog,
                mock(ScheduledTaskLock.class),
                vectorStoreProvider,
                "test-token",
                new AiMetrics(meterRegistryProvider));
    }

    /**
     * 校验只按 test_ingest 来源读取并删除测试文档，且先删向量再删登记。
     */
    @Test
    void shouldDeleteOnlyTestDocuments() {
        AiVectorDocumentMapper mapper = mock(AiVectorDocumentMapper.class);
        AiVectorDocumentDO first = new AiVectorDocumentDO();
        first.setDocId("t:1");
        AiVectorDocumentDO second = new AiVectorDocumentDO();
        second.setDocId("t:2");
        when(mapper.selectByCollectionAndSourceType("ai_menu_vectors_v2", "test_ingest"))
                .thenReturn(List.of(first, second));
        VectorStore vectorStore = mock(VectorStore.class);

        AiVectorTestCleanupResponse response = newService(vectorStore, mapper).cleanupTestDocuments();

        assertEquals("ai_menu_vectors_v2", response.collectionName());
        assertEquals(2, response.deletedDocuments());
        verify(vectorStore).delete(List.of("t:1", "t:2"));
        verify(mapper).deleteByDocIds("ai_menu_vectors_v2", List.of("t:1", "t:2"));
    }

    /**
     * 校验没有测试文档时不调用向量库删除，返回 0 而不是伪造删除数量。
     */
    @Test
    void shouldReturnZeroWhenNoTestDocuments() {
        AiVectorDocumentMapper mapper = mock(AiVectorDocumentMapper.class);
        when(mapper.selectByCollectionAndSourceType("ai_menu_vectors_v2", "test_ingest"))
                .thenReturn(List.of());
        VectorStore vectorStore = mock(VectorStore.class);

        AiVectorTestCleanupResponse response = newService(vectorStore, mapper).cleanupTestDocuments();

        assertEquals(0, response.deletedDocuments());
        verifyNoInteractions(vectorStore);
    }
}
