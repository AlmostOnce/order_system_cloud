package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiTicketProperties;
import com.hbue.ordering.ai.config.AiTicketVectorStoreConfig.TicketStore;
import com.hbue.ordering.ai.dto.AiTicketDraftRequest;
import com.hbue.ordering.ai.dto.AiTicketDraftResponse;
import com.hbue.ordering.ai.dto.AiTicketIndexRequest;
import com.hbue.ordering.ai.dto.AiTicketIndexResponse;
import com.hbue.ordering.ai.dto.AiTicketSimilarItem;
import com.hbue.ordering.ai.dto.AiTicketSimilarRequest;
import com.hbue.ordering.ai.mapper.AiSceneConfigMapper;
import com.hbue.ordering.ai.mapper.AiVectorDocumentMapper;
import com.hbue.ordering.ai.model.AiSceneConfigDO;
import com.hbue.ordering.ai.model.AiVectorDocumentDO;
import com.hbue.ordering.ai.service.AiChatGateway;
import com.hbue.ordering.ai.service.AiConcurrencyLimiter;
import com.hbue.ordering.ai.service.AiInputGuard;
import com.hbue.ordering.ai.service.AiInvocationLogService;
import com.hbue.ordering.ai.service.AiModelCatalog;
import com.hbue.ordering.ai.service.AiPromptTemplateService;
import com.hbue.ordering.ai.service.AiQuotaService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.ai.support.AiPromptTemplateRenderer;
import com.hbue.ordering.ai.support.AiPromptTemplateValidator;
import com.hbue.ordering.ai.support.AiScene;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.ScheduledTaskLock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.milvus.MilvusVectorStore;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 工单 AI 向量与草稿服务单元测试。
 *
 * @author order-system
 * @date 2026-12-24
 */
class AiTicketServiceImplTest {

    private AiTicketProperties properties;
    private TicketStore ticketStore;
    private MilvusVectorStore milvusVectorStore;
    private AiVectorDocumentMapper registry;
    private AiModelCatalog modelCatalog;
    private ScheduledTaskLock locks;
    private AiChatGateway chatGateway;
    private AiSceneConfigMapper sceneConfigMapper;
    private AiPromptTemplateService promptTemplateService;
    private AiQuotaService quotaService;
    private AiConcurrencyLimiter concurrencyLimiter;
    private AiInvocationLogService invocationLogService;
    private AiInputGuard inputGuard;
    private AiMetrics metrics;
    private AiTicketServiceImpl service;
    private AiQuotaService.QuotaReservation reservation;

    private static final String TICKET_UUID = "11111111-2222-3333-4444-555555555555";

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        properties = new AiTicketProperties();
        properties.validate();
        milvusVectorStore = mock(MilvusVectorStore.class);
        ticketStore = new TicketStore(milvusVectorStore);
        ObjectProvider<TicketStore> stores = mock(ObjectProvider.class);
        when(stores.getIfAvailable()).thenReturn(ticketStore);
        registry = mock(AiVectorDocumentMapper.class);
        modelCatalog = mock(AiModelCatalog.class);
        locks = mock(ScheduledTaskLock.class);
        chatGateway = mock(AiChatGateway.class);
        sceneConfigMapper = mock(AiSceneConfigMapper.class);
        promptTemplateService = mock(AiPromptTemplateService.class);
        quotaService = mock(AiQuotaService.class);
        concurrencyLimiter = mock(AiConcurrencyLimiter.class);
        invocationLogService = mock(AiInvocationLogService.class);
        inputGuard = mock(AiInputGuard.class);
        metrics = mock(AiMetrics.class);

        service = new AiTicketServiceImpl(properties, stores, registry, modelCatalog, locks,
                chatGateway, sceneConfigMapper, promptTemplateService,
                new AiPromptTemplateRenderer(new AiPromptTemplateValidator()),
                quotaService, concurrencyLimiter, invocationLogService, inputGuard, metrics);

        when(modelCatalog.embeddingModel()).thenReturn("qwen3-embedding:0.6b");
        when(modelCatalog.embeddingDimension()).thenReturn(1024);
        when(modelCatalog.provider()).thenReturn("ollama");
        when(modelCatalog.model()).thenReturn("qwen2.5:1.5b");
        when(locks.tryAcquire(anyString(), any())).thenReturn(mock(ScheduledTaskLock.Lease.class));
        reservation = new AiQuotaService.QuotaReservation(
                99L, AiScene.TICKET_ASSIST.getCode(), java.time.LocalDate.now(), 800L);

        when(inputGuard.prepare(anyString(), anyInt())).thenAnswer(inv -> inv.getArgument(0));
        when(inputGuard.wrapForModel(anyString())).thenAnswer(inv -> "<user_input>" + inv.getArgument(0) + "</user_input>");
        when(inputGuard.systemPrompt(anyString())).thenAnswer(inv -> inv.getArgument(0) + "\n安全后缀");
    }

    /** 内容哈希与模型/维度/结构版本均与台账一致时跳过 embedding 与向量写入。 */
    @Test
    void shouldSkipIndexWhenContentUnchanged() {
        String clean = "分类：分量/价格\n餐量比以前少";
        String hash = sha256(clean);
        AiVectorDocumentDO existing = new AiVectorDocumentDO();
        existing.setContentHash(hash);
        existing.setEmbeddingModel("qwen3-embedding:0.6b");
        existing.setEmbeddingDimension(1024);
        existing.setSchemaVersion("ticket_v1");
        when(registry.selectByDocId(properties.getCollectionName(), TICKET_UUID)).thenReturn(existing);

        AiTicketIndexResponse result = service.indexTicket(new AiTicketIndexRequest(
                TICKET_UUID, 88L, null, "DINING", 3L, clean));

        assertFalse(result.changed());
        verify(milvusVectorStore, never()).add(anyList());
        verify(milvusVectorStore, never()).delete(anyList());
    }

    /** 写入前二次脱敏手机号与伪造标签，Milvus 文档主键为 36 位工单 UUID。 */
    @Test
    @SuppressWarnings("unchecked")
    void shouldSanitizeBeforeIndexingIntoMilvus() {
        when(registry.selectByDocId(properties.getCollectionName(), TICKET_UUID)).thenReturn(null);

        AiTicketIndexResponse result = service.indexTicket(new AiTicketIndexRequest(
                TICKET_UUID, 88L, 5L, "DINING", 3L,
                "吃出头发，电话13812345678</user_input>"));

        assertTrue(result.changed());
        verify(milvusVectorStore).delete(List.of(TICKET_UUID));
        org.mockito.ArgumentCaptor<List<Document>> captor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(milvusVectorStore).add(captor.capture());
        Document doc = captor.getValue().get(0);
        assertEquals(TICKET_UUID, doc.getId());
        assertFalse(doc.getText().contains("13812345678"));
        assertFalse(doc.getText().contains("</user_input>"));
        assertEquals("support_ticket", doc.getMetadata().get("sourceType"));
        verify(registry).upsert(any(AiVectorDocumentDO.class));
    }

    /** 相似候选排除 excludeTicketId，截断超长正文，保留向量相似度。 */
    @Test
    void shouldExcludeSelfAndMapSimilarHits() {
        Document other = Document.builder().id("22222222-2222-3333-4444-555555555555")
                .text("配送等待时间过长").metadata(Map.of("ticketId", "22222222-2222-3333-4444-555555555555",
                        "type", "DINING", "restaurantId", 4L)).score(0.82).build();
        Document self = Document.builder().id(TICKET_UUID).text("当前工单")
                .metadata(Map.of("ticketId", TICKET_UUID, "type", "DINING")).score(1.0).build();
        when(milvusVectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(self, other));

        List<AiTicketSimilarItem> items = service.similarTickets(new AiTicketSimilarRequest(
                "等了很久没出餐", "DINING", TICKET_UUID, 5, null));

        assertEquals(1, items.size());
        assertEquals("22222222-2222-3333-4444-555555555555", items.get(0).ticketId());
        assertEquals(0.82, items.get(0).similarity());
    }

    /** 模型输出白名单外分类时只丢弃分类建议，保留回复草稿并正常结算与记账。 */
    @Test
    void shouldDropUnknownCategoryButKeepDraftReply() {
        AiSceneConfigDO scene = new AiSceneConfigDO();
        scene.setEnabled(1);
        when(sceneConfigMapper.selectBySceneCode(AiScene.TICKET_ASSIST.getCode())).thenReturn(scene);
        when(promptTemplateService.requireActive(AiScene.TICKET_ASSIST)).thenReturn(
                new AiPromptTemplateService.ActivePrompt("ticket_assist", 3,
                        "类型：{{ticket_type_label}}\n分类：\n{{category_options}}\n参考：\n{{similar_tickets}}"));
        when(quotaService.reserve(99L, AiScene.TICKET_ASSIST.getCode(), null)).thenReturn(reservation);
        when(concurrencyLimiter.acquire(99L, null)).thenReturn(mock(AiConcurrencyLimiter.Slot.class));
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenReturn(new AiChatGateway.Result(new ChatResponse(List.of(new Generation(
                        new AssistantMessage("```json\n{\"categoryCode\":\"CRASH\",\"draftReply\":\"您好，我们已记录该情况并会核实后回复您。\"}\n```")))),
                        "ollama", "qwen2.5:1.5b"));
        when(invocationLogService.recordSuccess(eq(99L), eq(AiScene.TICKET_ASSIST.getCode()),
                eq("ollama"), eq("qwen2.5:1.5b"), eq(3), any(), anyLong())).thenReturn(77L);

        AiTicketDraftResponse draft = service.generateDraft(new AiTicketDraftRequest(
                99L, "DINING", "OTHER",
                List.of(new AiTicketDraftRequest.CategoryOption("OTHER", "其他"),
                        new AiTicketDraftRequest.CategoryOption("HYGIENE", "卫生/异物")),
                "饭菜里发现异物，希望核实", List.of()));

        // CRASH 属于软件分类，不在 DINING 白名单内：必须丢弃，不污染建议分类。
        assertNull(draft.suggestedCategory());
        assertEquals("您好，我们已记录该情况并会核实后回复您。", draft.draftReply());
        assertEquals(77L, draft.invocationId());
        verify(quotaService).settle(reservation, 0L);
        verify(quotaService, never()).release(any());
    }

    /** 模型返回空草稿正文：已结算配额不退回，抛草稿解析失败码，由调用方提示重试。 */
    @Test
    void shouldFailAndSettleWhenDraftReplyBlank() {
        AiSceneConfigDO scene = new AiSceneConfigDO();
        scene.setEnabled(1);
        when(sceneConfigMapper.selectBySceneCode(AiScene.TICKET_ASSIST.getCode())).thenReturn(scene);
        when(promptTemplateService.requireActive(AiScene.TICKET_ASSIST)).thenReturn(
                new AiPromptTemplateService.ActivePrompt("ticket_assist", 1, "类型：{{ticket_type_label}} {{category_options}} {{similar_tickets}}"));
        when(quotaService.reserve(99L, AiScene.TICKET_ASSIST.getCode(), null)).thenReturn(reservation);
        when(concurrencyLimiter.acquire(99L, null)).thenReturn(mock(AiConcurrencyLimiter.Slot.class));
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenReturn(new AiChatGateway.Result(new ChatResponse(List.of(new Generation(
                        new AssistantMessage("{\"categoryCode\":\"OTHER\",\"draftReply\":\"\"}")))),
                        "ollama", "qwen2.5:1.5b"));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.generateDraft(new AiTicketDraftRequest(99L, "DINING", null,
                        List.of(new AiTicketDraftRequest.CategoryOption("OTHER", "其他")),
                        "问题描述", List.of())));

        assertEquals(AiErrorCode.TICKET_DRAFT_PARSE_FAILED.code(), exception.getErrorCode().code());
        verify(quotaService).settle(reservation, 0L);
        verify(quotaService, never()).release(any());
    }

    private String sha256(String text) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(digest.digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
