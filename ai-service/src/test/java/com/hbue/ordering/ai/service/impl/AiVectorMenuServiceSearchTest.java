package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.dto.AiVectorSearchRequest;
import com.hbue.ordering.ai.dto.AiVectorSearchResponse;
import com.hbue.ordering.ai.mapper.AiVectorDocumentMapper;
import com.hbue.ordering.ai.service.AiModelCatalog;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.ScheduledTaskLock;
import com.hbue.ordering.product.api.searchclient.ProductSearchSourceClient;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 菜单语义检索消费契约单元测试。
 *
 * <p>固定 P0-1 的核心约定：检索命中必须带 {@code sourceType} 与 {@code snapshotAt}，
 * 调用方据此判断来源域与数据新鲜度；旧版本同步写入的文档没有快照时间时返回 null，
 * 表示「新鲜度未知」而不是伪造一个当前时间。测试不连接 Milvus 与 Ollama，用
 * {@link VectorStore} 桩返回固定文档，可在本地离线执行。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
class AiVectorMenuServiceSearchTest {

    /**
     * 创建被测服务，除 VectorStore 与模型配置外全部使用桩对象。
     *
     * @param vectorStore 返回固定检索结果的向量库桩
     * @return 菜单向量服务实例
     */
    @SuppressWarnings("unchecked")
    private AiVectorMenuServiceImpl newService(VectorStore vectorStore) {
        ObjectProvider<VectorStore> vectorStoreProvider = mock(ObjectProvider.class);
        when(vectorStoreProvider.getIfAvailable()).thenReturn(vectorStore);
        ObjectProvider<MeterRegistry> meterRegistryProvider = mock(ObjectProvider.class);
        when(meterRegistryProvider.getIfAvailable()).thenReturn(null);
        AiModelCatalog modelCatalog = mock(AiModelCatalog.class);
        when(modelCatalog.collectionName()).thenReturn("ai_menu_vectors_v2");
        when(modelCatalog.embeddingModel()).thenReturn("qwen3-embedding:0.6b");
        return new AiVectorMenuServiceImpl(
                mock(ProductSearchSourceClient.class),
                mock(AiVectorDocumentMapper.class),
                new AiProperties(),
                modelCatalog,
                mock(ScheduledTaskLock.class),
                vectorStoreProvider,
                "test-token",
                new AiMetrics(meterRegistryProvider));
    }

    /**
     * 构造一个带完整 metadata 的菜品向量文档。
     *
     * @param includeSnapshotAt 是否包含快照时间字段，用于覆盖旧版本文档
     * @return Spring AI 文档
     */
    private Document menuDocument(boolean includeSnapshotAt) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("sourceType", "menu_product");
        if (includeSnapshotAt) {
            metadata.put("snapshotAt", "2026-12-18T02:00:00Z");
        }
        metadata.put("productId", 1L);
        metadata.put("productName", "青菜粥");
        metadata.put("windowId", 3L);
        metadata.put("restaurantId", 1L);
        metadata.put("price", "12.50");
        return Document.builder()
                .id("menu:1")
                .text("菜品名称：青菜粥")
                .metadata(metadata)
                .score(0.87)
                .build();
    }

    /**
     * 校验命中结果透传来源类型与快照时间，并正确还原价格与相似度。
     */
    @Test
    void shouldExposeSourceTypeAndSnapshotAtInHits() {
        VectorStore vectorStore = mock(VectorStore.class);
        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of(menuDocument(true)));
        AiVectorSearchRequest request = new AiVectorSearchRequest();
        request.setQuery("清淡的粥");

        AiVectorSearchResponse response = newService(vectorStore).searchMenu(request);

        assertEquals(1, response.hits().size());
        assertEquals("menu_product", response.hits().get(0).sourceType());
        assertEquals("2026-12-18T02:00:00Z", response.hits().get(0).snapshotAt());
        assertEquals(Long.valueOf(1L), response.hits().get(0).productId());
        assertEquals(0, new BigDecimal("12.50").compareTo(response.hits().get(0).price()));
        assertEquals(0.87d, response.hits().get(0).score());
    }

    /**
     * 校验旧版本同步写入、没有快照时间的文档返回 null，调用方可据此标记「新鲜度未知」。
     */
    @Test
    void shouldReturnNullSnapshotAtForLegacyDocuments() {
        VectorStore vectorStore = mock(VectorStore.class);
        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of(menuDocument(false)));
        AiVectorSearchRequest request = new AiVectorSearchRequest();
        request.setQuery("清淡的粥");

        AiVectorSearchResponse response = newService(vectorStore).searchMenu(request);

        assertEquals(1, response.hits().size());
        assertNull(response.hits().get(0).snapshotAt());
    }

    /**
     * 校验空查询词在调用向量库前被拒绝，错误码为统一的输入非法。
     */
    @Test
    void shouldRejectBlankQueryBeforeCallingVectorStore() {
        VectorStore vectorStore = mock(VectorStore.class);
        AiVectorSearchRequest request = new AiVectorSearchRequest();
        request.setQuery("   ");

        BusinessException exception = assertThrows(BusinessException.class,
                () -> newService(vectorStore).searchMenu(request));

        assertEquals(AiErrorCode.INVALID_INPUT.code(), exception.getErrorCode().code());
    }

    /**
     * 校验非正的过滤 ID 在调用向量库前被拒绝，避免内部调用绕过 Bean Validation。
     */
    @Test
    void shouldRejectNonPositiveFilterIdsBeforeCallingVectorStore() {
        VectorStore vectorStore = mock(VectorStore.class);
        AiVectorSearchRequest request = new AiVectorSearchRequest();
        request.setQuery("清淡的粥");
        request.setWindowId(0L);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> newService(vectorStore).searchMenu(request));

        assertEquals(AiErrorCode.INVALID_INPUT.code(), exception.getErrorCode().code());
        verifyNoInteractions(vectorStore);
    }
}
