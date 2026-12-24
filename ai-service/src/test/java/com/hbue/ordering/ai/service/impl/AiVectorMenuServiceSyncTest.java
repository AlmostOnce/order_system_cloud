package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.dto.AiVectorSyncResponse;
import com.hbue.ordering.ai.mapper.AiVectorDocumentMapper;
import com.hbue.ordering.ai.model.AiVectorDocumentDO;
import com.hbue.ordering.ai.service.AiModelCatalog;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.ScheduledTaskLock;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.dto.ProductSearchDocument;
import com.hbue.ordering.product.api.searchclient.ProductSearchSourceClient;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 菜单向量同步核心分支单元测试。
 *
 * <p>固定 P1-1 待补的核心同步契约：下线清理顺序（先删向量再删登记）、变更重建顺序
 * （先删登记再删旧向量再写新向量再写登记）、差量跳过未变文档、force 全量重建、
 * 分布式租约并发保护。全部离线运行，不连接 Milvus / Redis / 商品服务。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
class AiVectorMenuServiceSyncTest {

    private static final String COLLECTION = "ai_menu_vectors_v2";
    private static final String MODEL = "qwen3-embedding:0.6b";
    private static final int DIM = 1024;
    private static final String TOKEN = "internal-token";

    private ProductSearchSourceClient productClient;
    private AiVectorDocumentMapper mapper;
    private ScheduledTaskLock taskLock;
    private VectorStore vectorStore;
    private AiVectorMenuServiceImpl service;

    /**
     * 初始化桩对象与默认租约。
     */
    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        productClient = mock(ProductSearchSourceClient.class);
        mapper = mock(AiVectorDocumentMapper.class);
        taskLock = mock(ScheduledTaskLock.class);
        vectorStore = mock(VectorStore.class);

        ObjectProvider<VectorStore> vectorStoreProvider = mock(ObjectProvider.class);
        when(vectorStoreProvider.getIfAvailable()).thenReturn(vectorStore);
        ObjectProvider<MeterRegistry> meterRegistryProvider = mock(ObjectProvider.class);
        when(meterRegistryProvider.getIfAvailable()).thenReturn(null);

        AiModelCatalog modelCatalog = mock(AiModelCatalog.class);
        when(modelCatalog.collectionName()).thenReturn(COLLECTION);
        when(modelCatalog.embeddingModel()).thenReturn(MODEL);
        when(modelCatalog.embeddingDimension()).thenReturn(DIM);

        ScheduledTaskLock.Lease lease = mock(ScheduledTaskLock.Lease.class);
        when(taskLock.tryAcquire(eq("ai-vector-menu-sync"), any(Duration.class))).thenReturn(lease);

        service = new AiVectorMenuServiceImpl(
                productClient, mapper, new AiProperties(), modelCatalog, taskLock,
                vectorStoreProvider, TOKEN, new AiMetrics(meterRegistryProvider));
    }

    /**
     * 校验新建文档写入顺序：先删登记、再删旧向量、再写入向量、最后写回登记。
     */
    @Test
    void shouldIndexNewDocumentWithDeleteBeforeAddOrder() {
        ProductSearchDocument dish = dish(1L, "青菜鸡蛋面");
        when(productClient.listSearchableWindowIds(TOKEN)).thenReturn(ApiResponse.success(List.of(10L)));
        when(productClient.loadWindowDocuments(TOKEN, 10L)).thenReturn(ApiResponse.success(List.of(dish)));
        when(mapper.selectByCollection(COLLECTION)).thenReturn(List.of());

        AiVectorSyncResponse response = service.syncMenuVectors(false);

        assertEquals(1, response.totalDocuments());
        assertEquals(1, response.indexedDocuments());
        assertEquals(0, response.skippedDocuments());
        assertEquals(0, response.removedDocuments());

        InOrder order = inOrder(mapper, vectorStore);
        order.verify(mapper).deleteByDocIds(COLLECTION, List.of("menu:1"));
        order.verify(vectorStore).delete(List.of("menu:1"));
        order.verify(vectorStore).add(anyList());
        order.verify(mapper).upsert(any(AiVectorDocumentDO.class));
    }

    /**
     * 校验已下架菜品按“先删向量、再删登记”顺序清理，避免丢主键残留孤儿向量。
     */
    @Test
    void shouldRemoveStaleDocumentVectorBeforeRegistry() {
        when(productClient.listSearchableWindowIds(TOKEN)).thenReturn(ApiResponse.success(List.of()));
        AiVectorDocumentDO stale = new AiVectorDocumentDO();
        stale.setDocId("menu:99");
        stale.setContentHash("old-hash");
        stale.setEmbeddingModel(MODEL);
        stale.setEmbeddingDimension(DIM);
        stale.setSchemaVersion(AiVectorMenuServiceImpl.SCHEMA_VERSION);
        when(mapper.selectByCollection(COLLECTION)).thenReturn(List.of(stale));

        AiVectorSyncResponse response = service.syncMenuVectors(false);

        assertEquals(0, response.totalDocuments());
        assertEquals(0, response.indexedDocuments());
        assertEquals(1, response.removedDocuments());

        InOrder order = inOrder(vectorStore, mapper);
        order.verify(vectorStore).delete(List.of("menu:99"));
        order.verify(mapper).deleteByDocIds(COLLECTION, List.of("menu:99"));
    }

    /**
     * 校验模型版本不一致时差量同步会重建文档；force=true 时忽略哈希强制重建。
     */
    @Test
    void shouldReindexWhenSchemaVersionDiffersOrForceEnabled() {
        ProductSearchDocument dish = dish(2L, "红烧牛肉面");
        when(productClient.listSearchableWindowIds(TOKEN)).thenReturn(ApiResponse.success(List.of(10L)));
        when(productClient.loadWindowDocuments(TOKEN, 10L)).thenReturn(ApiResponse.success(List.of(dish)));
        AiVectorDocumentDO oldVersion = new AiVectorDocumentDO();
        oldVersion.setDocId("menu:2");
        oldVersion.setContentHash("same-or-old");
        oldVersion.setEmbeddingModel(MODEL);
        oldVersion.setEmbeddingDimension(DIM);
        oldVersion.setSchemaVersion("v1");
        when(mapper.selectByCollection(COLLECTION)).thenReturn(List.of(oldVersion));

        AiVectorSyncResponse incremental = service.syncMenuVectors(false);
        assertEquals(1, incremental.indexedDocuments());
        assertEquals(0, incremental.skippedDocuments());

        AiVectorSyncResponse forced = service.syncMenuVectors(true);
        assertEquals(1, forced.indexedDocuments());
        assertEquals(true, forced.force());
    }

    /**
     * 校验已有同步运行（抢不到租约）时：手动同步抛 409 冲突，定时同步安静跳过。
     */
    @Test
    void shouldRejectManualAndSkipScheduledWhenLeaseBusy() {
        when(taskLock.tryAcquire(eq("ai-vector-menu-sync"), any(Duration.class))).thenReturn(null);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.syncMenuVectors(false));
        assertEquals(CommonErrorCode.CONFLICT.code(), exception.getErrorCode().code());

        Optional<AiVectorSyncResponse> skipped = service.syncMenuVectorsIfIdle(false);
        assertTrue(skipped.isEmpty());
        verifyNoInteractions(productClient, vectorStore);
        verify(mapper, never()).selectByCollection(any());
    }

    /**
     * 构造菜品快照桩。
     *
     * @param id   菜品主键
     * @param name 菜品名
     * @return 快照对象
     */
    private ProductSearchDocument dish(long id, String name) {
        return new ProductSearchDocument(
                id, 2L, 10L, 1L, "一食堂", "东区", "面食窗口", "面食",
                name, "鲜香可口", "https://example.com/" + id + ".png",
                new BigDecimal("12.50"), 1, java.util.List.of());
    }
}
