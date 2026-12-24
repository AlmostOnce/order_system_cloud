package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.dto.AiVectorSyncResponse;
import com.hbue.ordering.ai.mapper.AiVectorDocumentMapper;
import com.hbue.ordering.ai.model.AiVectorDocumentDO;
import com.hbue.ordering.ai.service.AiModelCatalog;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.ScheduledTaskLock;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.dto.ProductSearchDocument;
import com.hbue.ordering.product.api.searchclient.ProductSearchSourceClient;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 菜单向量增量同步（窗口级 / 菜品级）单元测试。
 *
 * <p>固定增量路径的关键契约：窗口级删除只作用于本窗口、窗口停用时整窗清理、
 * 菜品下架删单条、菜品换窗口时不误删而是改刷所属窗口、未登记菜品不产生写操作、
 * 内容未变不调用 embedding、租约被占时安静跳过。全部离线运行，不连接
 * Milvus / Redis / 商品服务。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
class AiVectorMenuIncrementalSyncTest {

    private static final String COLLECTION = "ai_menu_vectors_v2";
    private static final String MODEL = "qwen3-embedding:0.6b";
    private static final int DIM = 1024;
    private static final String TOKEN = "internal-token";
    private static final String MENU_SOURCE = AiVectorMenuServiceImpl.SOURCE_TYPE_MENU_PRODUCT;

    private ProductSearchSourceClient productClient;
    private AiVectorDocumentMapper mapper;
    private ScheduledTaskLock taskLock;
    private VectorStore vectorStore;
    private AiVectorMenuServiceImpl service;

    /**
     * 初始化桩对象与默认可用租约。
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
     * 窗口级同步只删除本窗口内已消失的登记，不读取也不删除其它窗口的数据。
     */
    @Test
    void shouldRemoveOnlyStaleDocumentsOfTargetWindow() {
        when(productClient.loadWindowDocuments(TOKEN, 10L))
                .thenReturn(ApiResponse.success(List.of(dish(1L, "青菜鸡蛋面", 10L))));
        AiVectorDocumentDO stale = registered("menu:2", 10L);
        when(mapper.selectByWindow(COLLECTION, MENU_SOURCE, 10L)).thenReturn(List.of(stale));

        AiVectorSyncResponse response = service.syncMenuWindowIfIdle(10L).orElseThrow();

        assertEquals(1, response.totalDocuments());
        assertEquals(1, response.indexedDocuments());
        assertEquals(1, response.removedDocuments());
        // 只按窗口读取登记，不做全量读取，避免把其它窗口的文档纳入删除范围。
        verify(mapper, never()).selectByCollection(any());
        InOrder order = inOrder(vectorStore, mapper);
        order.verify(vectorStore).delete(List.of("menu:2"));
        order.verify(mapper).deleteByDocIds(COLLECTION, List.of("menu:2"));

        // 新写入的登记行必须带上窗口 ID，否则后续窗口级删除找不到它。
        ArgumentCaptor<AiVectorDocumentDO> captor = ArgumentCaptor.forClass(AiVectorDocumentDO.class);
        verify(mapper).upsert(captor.capture());
        assertEquals(10L, captor.getValue().getWindowId());
    }

    /**
     * 窗口停用时商品服务返回空快照，本窗口全部向量与登记都要删除。
     */
    @Test
    void shouldRemoveWholeWindowWhenWindowDisabled() {
        when(productClient.loadWindowDocuments(TOKEN, 10L)).thenReturn(ApiResponse.success(List.of()));
        when(mapper.selectByWindow(COLLECTION, MENU_SOURCE, 10L))
                .thenReturn(List.of(registered("menu:1", 10L), registered("menu:2", 10L)));

        AiVectorSyncResponse response = service.syncMenuWindowIfIdle(10L).orElseThrow();

        assertEquals(0, response.totalDocuments());
        assertEquals(0, response.indexedDocuments());
        assertEquals(2, response.removedDocuments());
        InOrder order = inOrder(vectorStore, mapper);
        order.verify(vectorStore).delete(List.of("menu:1", "menu:2"));
        order.verify(mapper).deleteByDocIds(COLLECTION, List.of("menu:1", "menu:2"));
    }

    /**
     * 菜品快照为空且登记行属于事件窗口：按“先删向量、再删登记”删除该条。
     */
    @Test
    void shouldDeleteProductVectorWhenSnapshotEmptyAndWindowMatches() {
        when(mapper.selectByDocId(COLLECTION, "menu:5")).thenReturn(registered("menu:5", 10L));
        when(productClient.loadProductDocument(TOKEN, 10L, 5L)).thenReturn(ApiResponse.success(List.of()));

        AiVectorSyncResponse response = service.syncMenuProductIfIdle(10L, 5L).orElseThrow();

        assertEquals(0, response.indexedDocuments());
        assertEquals(1, response.removedDocuments());
        InOrder order = inOrder(vectorStore, mapper);
        order.verify(vectorStore).delete(List.of("menu:5"));
        order.verify(mapper).deleteByDocIds(COLLECTION, List.of("menu:5"));
    }

    /**
     * 菜品快照为空但登记行属于别的窗口：说明菜品仍在售（换档口），
     * 不能删除向量，改为刷新登记行所属窗口。
     */
    @Test
    void shouldRefreshRegistryWindowWhenProductMovedToAnotherWindow() {
        when(mapper.selectByDocId(COLLECTION, "menu:5")).thenReturn(registered("menu:5", 20L));
        when(productClient.loadProductDocument(TOKEN, 10L, 5L)).thenReturn(ApiResponse.success(List.of()));
        // 改刷登记行所属窗口：该窗口仍有菜品，会重新登记。
        when(productClient.loadWindowDocuments(TOKEN, 20L))
                .thenReturn(ApiResponse.success(List.of(dish(6L, "红烧牛肉面", 20L))));
        when(mapper.selectByWindow(COLLECTION, MENU_SOURCE, 20L)).thenReturn(List.of());

        AiVectorSyncResponse response = service.syncMenuProductIfIdle(10L, 5L).orElseThrow();

        assertEquals(1, response.indexedDocuments());
        verify(productClient).loadWindowDocuments(TOKEN, 20L);
        // 不能把仍在售的菜品向量删掉。
        verify(mapper, never()).deleteByDocIds(COLLECTION, List.of("menu:5"));
        verify(vectorStore, never()).delete(List.of("menu:5"));
    }

    /**
     * 从未登记过的菜品且快照为空：没有向量可删，不产生任何写操作。
     */
    @Test
    void shouldSkipWhenProductNotRegisteredAndSnapshotEmpty() {
        when(mapper.selectByDocId(COLLECTION, "menu:9")).thenReturn(null);
        when(productClient.loadProductDocument(TOKEN, 10L, 9L)).thenReturn(ApiResponse.success(List.of()));

        AiVectorSyncResponse response = service.syncMenuProductIfIdle(10L, 9L).orElseThrow();

        assertEquals(0, response.removedDocuments());
        verifyNoInteractions(vectorStore);
    }

    /**
     * 内容与模型配置完全一致时跳过重建，不调用 embedding；登记行的内容哈希
     * 由首次写入后回读获得，验证哈希判定在增量路径上同样生效。
     */
    @Test
    void shouldSkipUnchangedProductWithoutEmbedding() {
        when(mapper.selectByDocId(COLLECTION, "menu:7")).thenReturn(null);
        when(productClient.loadProductDocument(TOKEN, 10L, 7L))
                .thenReturn(ApiResponse.success(List.of(dish(7L, "番茄鸡蛋面", 10L))));

        service.syncMenuProductIfIdle(10L, 7L).orElseThrow();
        ArgumentCaptor<AiVectorDocumentDO> captor = ArgumentCaptor.forClass(AiVectorDocumentDO.class);
        verify(mapper).upsert(captor.capture());
        AiVectorDocumentDO stored = captor.getValue();

        clearInvocations(mapper, vectorStore);
        when(mapper.selectByDocId(COLLECTION, "menu:7")).thenReturn(stored);

        AiVectorSyncResponse second = service.syncMenuProductIfIdle(10L, 7L).orElseThrow();

        assertEquals(0, second.indexedDocuments());
        assertEquals(1, second.skippedDocuments());
        verify(vectorStore, never()).add(anyList());
    }

    /**
     * 抢不到同步租约时安静跳过，不访问商品服务与向量库。
     */
    @Test
    void shouldReturnEmptyWhenLeaseBusy() {
        when(taskLock.tryAcquire(eq("ai-vector-menu-sync"), any(Duration.class))).thenReturn(null);

        Optional<AiVectorSyncResponse> windowResult = service.syncMenuWindowIfIdle(10L);
        Optional<AiVectorSyncResponse> productResult = service.syncMenuProductIfIdle(10L, 1L);

        assertTrue(windowResult.isEmpty());
        assertTrue(productResult.isEmpty());
        verifyNoInteractions(productClient, vectorStore);
    }

    /**
     * 参数为空时按输入错误拒绝，不能进入 SQL 查询。
     */
    @Test
    void shouldRejectNullIdentifiers() {
        BusinessException windowException = assertThrows(BusinessException.class,
                () -> service.syncMenuWindowIfIdle(null));
        assertEquals(AiErrorCode.INVALID_INPUT.code(), windowException.getErrorCode().code());

        BusinessException productException = assertThrows(BusinessException.class,
                () -> service.syncMenuProductIfIdle(10L, null));
        assertEquals(AiErrorCode.INVALID_INPUT.code(), productException.getErrorCode().code());
        verifyNoInteractions(productClient, vectorStore);
    }

    /**
     * 构造指定窗口的菜品快照桩。
     *
     * @param id       菜品主键
     * @param name     菜品名
     * @param windowId 档口 ID
     * @return 快照对象
     */
    private ProductSearchDocument dish(long id, String name, long windowId) {
        return new ProductSearchDocument(
                id, 2L, windowId, 1L, "一食堂", "东区", "面食窗口", "面食",
                name, "鲜香可口", "https://example.com/" + id + ".png",
                new BigDecimal("12.50"), 1, java.util.List.of());
    }

    /**
     * 构造已登记行桩：哈希与模型配置使用占位值，仅用于表达差量状态。
     *
     * @param docId    文档主键
     * @param windowId 登记时的档口 ID
     * @return 登记行
     */
    private AiVectorDocumentDO registered(String docId, Long windowId) {
        AiVectorDocumentDO row = new AiVectorDocumentDO();
        row.setDocId(docId);
        row.setWindowId(windowId);
        row.setSourceId(Long.parseLong(docId.substring(docId.indexOf(':') + 1)));
        row.setContentHash("old-hash");
        row.setEmbeddingModel(MODEL);
        row.setEmbeddingDimension(DIM);
        row.setSchemaVersion(AiVectorMenuServiceImpl.SCHEMA_VERSION);
        return row;
    }
}
