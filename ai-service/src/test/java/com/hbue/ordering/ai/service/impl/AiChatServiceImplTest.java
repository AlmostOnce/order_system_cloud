package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.dto.AiChatResponse;
import com.hbue.ordering.ai.dto.AiKnowledgeSearchHit;
import com.hbue.ordering.ai.dto.AiMessageOutboxCommand;
import com.hbue.ordering.ai.mapper.AiSceneConfigMapper;
import com.hbue.ordering.ai.model.AiSceneConfigDO;
import com.hbue.ordering.ai.model.AiTokenUsage;
import com.hbue.ordering.ai.service.AiChatGateway;
import com.hbue.ordering.ai.service.AiConcurrencyLimiter;
import com.hbue.ordering.ai.service.AiConversationMemory;
import com.hbue.ordering.ai.service.AiInputGuard;
import com.hbue.ordering.ai.service.AiInvocationLogService;
import com.hbue.ordering.ai.service.AiMemoryProposalService;
import com.hbue.ordering.ai.service.AiMessageOutboxService;
import com.hbue.ordering.ai.service.AiToolProvider;
import com.hbue.ordering.ai.service.AiUserMemoryService;
import com.hbue.ordering.ai.service.AiUserProfileService;
import com.hbue.ordering.ai.service.AiMenuCardResolver;
import com.hbue.ordering.ai.service.AiKnowledgeSearchService;
import com.hbue.ordering.ai.service.AiModelCatalog;
import com.hbue.ordering.ai.service.AiPromptTemplateService;
import com.hbue.ordering.ai.service.AiQuotaService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.ai.support.AiScene;
import com.hbue.ordering.common.core.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 对话编排单元测试。
 *
 * <p>固定 P1-1 要求的六条核心分支：场景关闭、Prompt 缺失、模型网关失败、成功结算与
 * 回写、空回答、空响应结构。测试用桩替换网关、配额、并发、记忆与投递，不连接真实
 * 模型、Redis、MySQL 或通知服务，可在本地离线运行。</p>
 *
 * <p>断言重点不是回答文案，而是成本与副作用边界：未结算的失败必须释放预留；已经
 * 产生 token 的空回答必须结算且不能释放；成功时才追加会话与投递展示消息。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
class AiChatServiceImplTest {

    /**
     * 被测对话服务。
     */
    private AiChatServiceImpl chatService;

    /**
     * 模型调用网关桩。
     */
    private AiChatGateway chatGateway;

    /**
     * 场景配置 Mapper 桩。
     */
    private AiSceneConfigMapper sceneConfigMapper;

    /**
     * Prompt 服务桩。
     */
    private AiPromptTemplateService promptTemplateService;

    /**
     * 配额服务桩。
     */
    private AiQuotaService quotaService;

    /**
     * 并发限流器桩。
     */
    private AiConcurrencyLimiter concurrencyLimiter;

    /**
     * 指标桩。
     */
    private AiMetrics metrics;

    /**
     * 输入防护桩。
     */
    private AiInputGuard inputGuard;

    /**
     * 审计桩。
     */
    private AiInvocationLogService invocationLogService;

    /**
     * 模型目录桩。
     */
    private AiModelCatalog modelCatalog;

    /**
     * 会话记忆桩。
     */
    private AiConversationMemory conversationMemory;

    /**
     * 展示消息投递桩。
     */
    private AiMessageOutboxService outboxService;

    private AiToolProvider toolProvider;

    private AiUserProfileService userProfileService;

    private AiUserMemoryService userMemoryService;

    /**
     * 长期记忆提议判定服务桩。默认返回 null（无提议），保证既有对话用例行为不变。
     */
    private AiMemoryProposalService memoryProposalService;

    /**
     * 配额预留凭据。
     */
    private AiQuotaService.QuotaReservation reservation;

    /**
     * 初始化所有桩与默认成功路径。
     */
    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        chatGateway = mock(AiChatGateway.class);
        sceneConfigMapper = mock(AiSceneConfigMapper.class);
        promptTemplateService = mock(AiPromptTemplateService.class);
        quotaService = mock(AiQuotaService.class);
        concurrencyLimiter = mock(AiConcurrencyLimiter.class);
        metrics = mock(AiMetrics.class);
        inputGuard = mock(AiInputGuard.class);
        invocationLogService = mock(AiInvocationLogService.class);
        modelCatalog = mock(AiModelCatalog.class);
        conversationMemory = mock(AiConversationMemory.class);
        outboxService = mock(AiMessageOutboxService.class);
        toolProvider = mock(AiToolProvider.class);
        userProfileService = mock(AiUserProfileService.class);
        when(userProfileService.resolveProfileSummary(anyLong(), any())).thenReturn("");
        userMemoryService = mock(AiUserMemoryService.class);
        memoryProposalService = mock(AiMemoryProposalService.class);
        when(userMemoryService.recall(anyLong(), anyString())).thenReturn(List.of());

        chatService = new AiChatServiceImpl(
                chatGateway, sceneConfigMapper, promptTemplateService, quotaService,
                concurrencyLimiter, metrics, inputGuard, invocationLogService,
                modelCatalog, conversationMemory, outboxService, toolProvider,
                mock(AiMenuCardResolver.class), mock(AiKnowledgeSearchService.class), userProfileService, userMemoryService, memoryProposalService);

        AiSceneConfigDO sceneConfig = new AiSceneConfigDO();
        sceneConfig.setEnabled(1);
        when(sceneConfigMapper.selectBySceneCode(AiScene.ASSISTANT.getCode())).thenReturn(sceneConfig);
        when(inputGuard.prepare(anyString())).thenAnswer(invocation -> invocation.getArgument(0));
        when(inputGuard.wrapForModel(anyString())).thenAnswer(invocation -> invocation.getArgument(0));
        when(inputGuard.systemPrompt(anyString())).thenAnswer(invocation -> invocation.getArgument(0));
        when(promptTemplateService.requireActive(AiScene.ASSISTANT))
                .thenReturn(new AiPromptTemplateService.ActivePrompt("assistant_default", 3, "系统提示"));
        when(modelCatalog.provider()).thenReturn("ollama");
        when(modelCatalog.model()).thenReturn("qwen2.5:1.5b");
        reservation = new AiQuotaService.QuotaReservation(
                7L, AiScene.ASSISTANT.getCode(), LocalDate.now(), 800);
        when(quotaService.reserve(7L, AiScene.ASSISTANT.getCode(), null)).thenReturn(reservation);
        AiConcurrencyLimiter.Slot slot = mock(AiConcurrencyLimiter.Slot.class);
        when(concurrencyLimiter.acquire(7L, null)).thenReturn(slot);
        when(conversationMemory.openSession(7L, AiScene.ASSISTANT.getCode(), "conv-1"))
                .thenReturn("session-1");
        when(conversationMemory.loadHistory("session-1", 7L)).thenReturn(List.of());
    }

    /**
     * 校验场景关闭时不预留配额、不调用模型，返回明确的场景关闭错误码。
     */
    @Test
    void shouldRejectWhenSceneDisabled() {
        AiSceneConfigDO disabled = new AiSceneConfigDO();
        disabled.setEnabled(0);
        when(sceneConfigMapper.selectBySceneCode(AiScene.ASSISTANT.getCode())).thenReturn(disabled);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> chatService.chat(7L, "你好", "conv-1", AiScene.ASSISTANT.getCode()));

        assertEquals(AiErrorCode.SCENE_DISABLED.code(), exception.getErrorCode().code());
        verifyNoInteractions(quotaService);
        verifyNoInteractions(chatGateway);
    }

    /**
     * 校验 Prompt 缺失时释放已经预留的配额，不调用模型。
     */
    @Test
    void shouldReleaseReservationWhenPromptMissing() {
        when(promptTemplateService.requireActive(AiScene.ASSISTANT))
                .thenThrow(new BusinessException(AiErrorCode.PROMPT_MISSING));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> chatService.chat(7L, "你好", "conv-1", AiScene.ASSISTANT.getCode()));

        assertEquals(AiErrorCode.PROMPT_MISSING.code(), exception.getErrorCode().code());
        verify(quotaService).release(reservation);
        verify(quotaService, never()).settle(any(), anyLong());
        verifyNoInteractions(chatGateway);
    }

    /**
     * 校验模型网关失败时释放预留、记录整体失败指标，并保留网关给出的错误码。
     */
    @Test
    void shouldReleaseReservationWhenGatewayFails() {
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenThrow(new BusinessException(AiErrorCode.MODEL_DEGRADED));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> chatService.chat(7L, "你好", "conv-1", AiScene.ASSISTANT.getCode()));

        assertEquals(AiErrorCode.MODEL_DEGRADED.code(), exception.getErrorCode().code());
        verify(quotaService).release(reservation);
        verify(quotaService, never()).settle(any(), anyLong());
        verify(metrics).chatFailure(
                eq(AiScene.ASSISTANT.getCode()), eq("ollama"), eq("qwen2.5:1.5b"),
                eq(AiErrorCode.MODEL_DEGRADED.code()), anyLong());
    }

    /**
     * 校验成功路径：按实际用量结算、追加会话、投递展示消息并写成功审计。
     */
    @Test
    void shouldSettleAndAuditSuccess() {
        when(invocationLogService.recordSuccess(
                anyLong(), anyString(), anyString(), anyString(),
                any(), any(AiTokenUsage.class), anyLong())).thenReturn(42L);
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenReturn(new AiChatGateway.Result(
                        answer("建议试试青菜粥"), "ollama", "qwen2.5:1.5b"));

        AiChatResponse response = chatService.chat(7L, "你好", "conv-1", AiScene.ASSISTANT.getCode());

        assertEquals(AiScene.ASSISTANT.getCode(), response.scene());
        assertEquals("conv-1", response.conversationId());
        assertEquals("建议试试青菜粥", response.answer());
        assertEquals(42L, response.invocationId());
        assertTrue(response.cards().isEmpty());
        verify(quotaService).settle(reservation, 0L);
        verify(quotaService, never()).release(any());
        verify(conversationMemory).appendTurn(
                eq("session-1"), eq(7L), anyString(), eq("建议试试青菜粥"));
        verify(outboxService).enqueueTurn(any(AiMessageOutboxCommand.class));
        verify(invocationLogService).recordSuccess(
                eq(7L), eq(AiScene.ASSISTANT.getCode()), eq("ollama"), eq("qwen2.5:1.5b"),
                eq(3), any(AiTokenUsage.class), anyLong());
        verify(metrics).chatSuccess(
                eq(AiScene.ASSISTANT.getCode()), eq("ollama"), eq("qwen2.5:1.5b"),
                any(AiTokenUsage.class), anyLong());
    }

    /**
     * 校验场景级参数下沉：场景行的每日配额、并发上限与总超时分别传给配额、限流与网关。
     */
    @Test
    void shouldApplySceneLevelParams() {
        AiSceneConfigDO sceneConfig = new AiSceneConfigDO();
        sceneConfig.setEnabled(1);
        sceneConfig.setTimeoutMs(15000);
        sceneConfig.setMaxUserConcurrency(2);
        sceneConfig.setSceneDailyTokens(9000L);
        when(sceneConfigMapper.selectBySceneCode(AiScene.ASSISTANT.getCode())).thenReturn(sceneConfig);
        var sceneReservation = new AiQuotaService.QuotaReservation(
                7L, AiScene.ASSISTANT.getCode(), LocalDate.now(), 800);
        when(quotaService.reserve(7L, AiScene.ASSISTANT.getCode(), 9000L)).thenReturn(sceneReservation);
        when(concurrencyLimiter.acquire(7L, 2)).thenReturn(mock(AiConcurrencyLimiter.Slot.class));
        var captor = org.mockito.ArgumentCaptor.forClass(AiChatGateway.CallContext.class);
        when(chatGateway.call(anyList(), captor.capture(), anyList()))
                .thenReturn(new AiChatGateway.Result(answer("好的"), "ollama", "qwen2.5:1.5b"));
        when(invocationLogService.recordSuccess(
                anyLong(), anyString(), anyString(), anyString(),
                any(), any(AiTokenUsage.class), anyLong())).thenReturn(1L);

        chatService.chat(7L, "你好", "conv-1", AiScene.ASSISTANT.getCode());

        verify(quotaService).reserve(7L, AiScene.ASSISTANT.getCode(), 9000L);
        verify(concurrencyLimiter).acquire(7L, 2);
        assertEquals(15000, captor.getValue().timeoutMs());
    }

    /** 帮助中心无匹配依据时直接返回，不能产生模型调用费用。 */
    @Test
    void helpCenterWithoutHitsSkipsModel() {
        var scene = AiScene.HELP_CENTER;
        var config = new AiSceneConfigDO();
        config.setEnabled(1);
        when(sceneConfigMapper.selectBySceneCode(scene.getCode())).thenReturn(config);
        when(promptTemplateService.requireActive(scene))
                .thenReturn(new AiPromptTemplateService.ActivePrompt("help_center", 1, "帮助问答"));
        var helpReservation = new AiQuotaService.QuotaReservation(7L, scene.getCode(), LocalDate.now(), 800);
        when(quotaService.reserve(7L, scene.getCode(), null)).thenReturn(helpReservation);
        var knowledge = mock(AiKnowledgeSearchService.class);
        // 帮助中心必须先确认知识库可用，否则会按 503 提前失败而不是走拒答分支。
        when(knowledge.isAvailable()).thenReturn(true);
        when(knowledge.search("退款规则", null, null, null)).thenReturn(List.of());
        var service = new AiChatServiceImpl(chatGateway, sceneConfigMapper, promptTemplateService, quotaService,
                concurrencyLimiter, metrics, inputGuard, invocationLogService, modelCatalog, conversationMemory,
                outboxService, toolProvider, mock(AiMenuCardResolver.class), knowledge, userProfileService, userMemoryService, memoryProposalService);
        var response = service.chat(7L, "退款规则", "conv-1", scene.getCode());
        assertTrue(response.answer().contains("未在知识库中找到"));
        verify(quotaService).settle(helpReservation, 0);
        verifyNoInteractions(chatGateway);
    }

    /**
     * 古诗场景：检索未命中时不拒答，仍按通用知识回答。
     *
     * <p>与帮助中心的差别就在这里：帮助中心没有依据必须固定拒答，古诗场景允许模型用
     * 常识作答。测试同时固定两个分类的检索调用，防止后续把分类过滤改成全分类检索。</p>
     */
    @Test
    void poetrySceneAnswersByCommonKnowledgeWhenNoHits() {
        var scene = AiScene.POETRY;
        AiSceneConfigDO config = new AiSceneConfigDO();
        config.setEnabled(1);
        when(sceneConfigMapper.selectBySceneCode(scene.getCode())).thenReturn(config);
        when(promptTemplateService.requireActive(scene))
                .thenReturn(new AiPromptTemplateService.ActivePrompt("poetry", 1, "古诗提示"));
        var poetryReservation = new AiQuotaService.QuotaReservation(
                7L, scene.getCode(), LocalDate.now(), 800);
        when(quotaService.reserve(7L, scene.getCode(), null)).thenReturn(poetryReservation);
        var knowledge = mock(AiKnowledgeSearchService.class);
        when(knowledge.isAvailable()).thenReturn(true);
        when(knowledge.search(anyString(), any(), any(), eq("tang-poetry"))).thenReturn(List.of());
        when(knowledge.search(anyString(), any(), any(), eq("tang-author"))).thenReturn(List.of());
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenReturn(new AiChatGateway.Result(
                        answer("《静夜思》通常认为是李白所作。"), "ollama", "qwen2.5:1.5b"));
        var service = new AiChatServiceImpl(chatGateway, sceneConfigMapper, promptTemplateService, quotaService,
                concurrencyLimiter, metrics, inputGuard, invocationLogService, modelCatalog, conversationMemory,
                outboxService, toolProvider, mock(AiMenuCardResolver.class), knowledge, userProfileService, userMemoryService, memoryProposalService);

        AiChatResponse response = service.chat(7L, "静夜思是谁写的", "conv-1", scene.getCode());

        assertEquals(scene.getCode(), response.scene());
        assertTrue(response.answer().contains("静夜思"));
        // 未命中也要真正调用模型，并回显实际生效的提供方与模型。
        verify(chatGateway).call(anyList(), any(AiChatGateway.CallContext.class), anyList());
        assertEquals("ollama", response.provider());
        // 古诗场景不装配业务工具，避免菜单、订单等实时工具进入无关对话。
        verify(toolProvider, never()).toolBinding(anyLong(), anyString(), anyString());
        verify(quotaService, never()).release(any());
    }

    /**
     * 工具在模型调用期间写入候选，回答结束后使用回查结果填充响应。
     * 回查器替身独立于商品服务，验证编排传递的是本轮候选。
     */
    @Test
    void shouldReturnResolvedCardsFromCurrentBinding() {
        var collected = new com.hbue.ordering.ai.support.AiReplyCards();
        var candidate = new com.hbue.ordering.ai.dto.AiMenuCard(1L, 2L, 3L,
                "菜品", "档口", "餐厅", new java.math.BigDecimal("5.00"), "", "");
        collected.add(candidate);
        when(toolProvider.toolBinding(7L, AiScene.ASSISTANT.getCode(), "Bearer test"))
                .thenReturn(new AiToolProvider.ToolBinding(List.of(), collected));
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenReturn(new AiChatGateway.Result(answer("推荐菜品"), "ollama", "qwen2.5:1.5b"));
        // 使用真实回查器配合商品客户端替身验证实时字段进入响应。
        var source = mock(com.hbue.ordering.product.api.searchclient.ProductSearchSourceClient.class);
        var current = new com.hbue.ordering.product.api.dto.ProductSearchDocument(
                1L, null, 2L, 3L, "餐厅", "", "档口", "", "新名称", "", "", new java.math.BigDecimal("6.00"), 0);
        when(source.loadProductDocument("internal", 2L, 1L))
                .thenReturn(com.hbue.ordering.common.response.ApiResponse.success(List.of(current)));
        var service = new AiChatServiceImpl(chatGateway, sceneConfigMapper, promptTemplateService, quotaService,
                concurrencyLimiter, metrics, inputGuard, invocationLogService, modelCatalog, conversationMemory,
                outboxService, toolProvider, new AiMenuCardResolverImpl(source, "internal"),
                mock(AiKnowledgeSearchService.class), userProfileService, userMemoryService, memoryProposalService);
        var response = service.chat(7L, "推荐菜品", "conv-1", AiScene.ASSISTANT.getCode(), "Bearer test");
        assertEquals(1, response.cards().size());
        assertEquals("新名称", response.cards().getFirst().productName());
        assertEquals(new java.math.BigDecimal("6.00"), response.cards().getFirst().price());
    }

    /**
     * 校验模型返回空回答时已经产生调用，必须结算且不能释放预留。
     */
    @Test
    void shouldSettleButNotReleaseWhenAnswerBlank() {
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenReturn(new AiChatGateway.Result(
                        answer("   "), "ollama", "qwen2.5:1.5b"));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> chatService.chat(7L, "你好", "conv-1", AiScene.ASSISTANT.getCode()));

        assertEquals(AiErrorCode.MODEL_UNAVAILABLE.code(), exception.getErrorCode().code());
        verify(quotaService).settle(reservation, 0L);
        verify(quotaService, never()).release(any());
        verify(invocationLogService).recordFailure(
                eq(7L), eq(AiScene.ASSISTANT.getCode()), eq("ollama"), eq("qwen2.5:1.5b"),
                eq(3), eq(AiErrorCode.MODEL_UNAVAILABLE.code()), anyLong());
        verify(conversationMemory, never()).appendTurn(any(), anyLong(), anyString(), anyString());
        verifyNoInteractions(outboxService);
    }

    /**
     * 校验模型返回空结构响应时未产生可信用量，释放预留并记录失败。
     */
    @Test
    void shouldReleaseReservationWhenResponseStructureEmpty() {
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenReturn(new AiChatGateway.Result(
                        new ChatResponse(List.of()), "ollama", "qwen2.5:1.5b"));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> chatService.chat(7L, "你好", "conv-1", AiScene.ASSISTANT.getCode()));

        assertEquals(AiErrorCode.MODEL_UNAVAILABLE.code(), exception.getErrorCode().code());
        verify(quotaService).release(reservation);
        verify(quotaService, never()).settle(any(), anyLong());
        verify(conversationMemory, never()).appendTurn(any(), anyLong(), anyString(), anyString());
        verifyNoInteractions(outboxService);
    }

    /**
     * 校验未登记的场景编码在任何配额或模型操作前被拒绝。
     */
    @Test
    void shouldRejectUnknownSceneBeforeQuota() {
        BusinessException exception = assertThrows(BusinessException.class,
                () -> chatService.chat(7L, "你好", "conv-1", "unknown_scene"));

        assertEquals(AiErrorCode.INVALID_INPUT.code(), exception.getErrorCode().code());
        verifyNoInteractions(quotaService);
        verifyNoInteractions(chatGateway);
    }

    /**
     * 校验场景编码大小写不敏感，但落库与配额仍使用枚举中的稳定小写编码。
     */
    @Test
    void shouldAcceptSceneCodeIgnoringCase() {
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenReturn(new AiChatGateway.Result(
                        answer("回答"), "ollama", "qwen2.5:1.5b"));

        AiChatResponse response = chatService.chat(7L, "你好", "conv-1", "ASSISTANT");

        assertEquals(AiScene.ASSISTANT.getCode(), response.scene());
        verify(quotaService).reserve(7L, AiScene.ASSISTANT.getCode(), null);
    }

    /**
     * 古诗场景：问题点名作者时只保留该作者的片段，去掉同题的其他作者。
     */
    @Test
    void poetrySceneKeepsSpecifiedAuthorOnly() {
        var knowledge = mock(AiKnowledgeSearchService.class);
        when(knowledge.isAvailable()).thenReturn(true);
        when(knowledge.search(anyString(), any(), any(), eq("tang-poetry"))).thenReturn(List.of(
                poemHit(11L, "《将进酒》 · 李白 · 古体", 0.92),
                poemHit(12L, "《将进酒》 · 李贺 · 古体", 0.90)));
        when(knowledge.search(anyString(), any(), any(), eq("tang-author"))).thenReturn(List.of());
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenReturn(new AiChatGateway.Result(answer("君不见黄河之水天上来。"), "ollama", "qwen2.5:1.5b"));
        var service = poetryService(knowledge);

        AiChatResponse response = service.chat(7L, "背李白的将进酒", "conv-1", AiScene.POETRY.getCode());

        // 来源由服务端追加，出现李白而不出现李贺即说明另一作者的片段没有进入上下文。
        assertTrue(response.answer().contains("李白"));
        assertFalse(response.answer().contains("李贺"));
    }

    /**
     * 古诗场景：同题多作者且问题未点名作者时反问，不调用模型、不产生 token。
     */
    @Test
    void poetrySceneAsksAuthorWhenSameTitleHasTwoAuthors() {
        var knowledge = mock(AiKnowledgeSearchService.class);
        when(knowledge.isAvailable()).thenReturn(true);
        when(knowledge.search(anyString(), any(), any(), eq("tang-poetry"))).thenReturn(List.of(
                poemHit(11L, "《将进酒》 · 李白 · 古体", 0.92),
                poemHit(12L, "《将进酒》 · 李贺 · 古体", 0.90)));
        when(knowledge.search(anyString(), any(), any(), eq("tang-author"))).thenReturn(List.of());
        var service = poetryService(knowledge);

        AiChatResponse response = service.chat(7L, "背诵将进酒", "conv-1", AiScene.POETRY.getCode());

        assertTrue(response.answer().contains("请告诉我"));
        assertTrue(response.answer().contains("李白"));
        assertTrue(response.answer().contains("李贺"));
        verifyNoInteractions(chatGateway);
        verify(quotaService).settle(any(AiQuotaService.QuotaReservation.class), eq(0L));
        verify(quotaService, never()).release(any());
    }

    /**
     * 构造一条诗作检索片段；引用位置使用解析器固定格式「《诗题》 · 作者 · 体裁」。
     *
     * @param docId   知识文档编号
     * @param section 引用位置
     * @param score   相似度
     * @return 检索片段
     */
    private AiKnowledgeSearchHit poemHit(long docId, String section, double score) {
        return new AiKnowledgeSearchHit(docId, "file-key-" + docId, "test", "tang-poetry",
                section, 0, "诗句正文", "2026-12-22", score);
    }

    /**
     * 装配启用中的古诗场景与通用桩，返回被测服务。
     *
     * @param knowledge 知识检索桩
     * @return 古诗场景的对话服务
     */
    private AiChatServiceImpl poetryService(AiKnowledgeSearchService knowledge) {
        AiSceneConfigDO config = new AiSceneConfigDO();
        config.setEnabled(1);
        when(sceneConfigMapper.selectBySceneCode(AiScene.POETRY.getCode())).thenReturn(config);
        when(promptTemplateService.requireActive(AiScene.POETRY))
                .thenReturn(new AiPromptTemplateService.ActivePrompt("poetry", 2, "古诗提示"));
        when(quotaService.reserve(7L, AiScene.POETRY.getCode(), null)).thenReturn(
                new AiQuotaService.QuotaReservation(7L, AiScene.POETRY.getCode(), LocalDate.now(), 800));
        return new AiChatServiceImpl(chatGateway, sceneConfigMapper, promptTemplateService, quotaService,
                concurrencyLimiter, metrics, inputGuard, invocationLogService, modelCatalog, conversationMemory,
                outboxService, toolProvider, mock(AiMenuCardResolver.class), knowledge, userProfileService, userMemoryService, memoryProposalService);
    }

    /**
     * 构造一个成功响应。
     *
     * @param text 回答文本
     * @return 模型响应
     */
    private ChatResponse answer(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    /**
     * 校验学生对话入口 /ai/chat 拒绝内部结构化场景（search_intent）与管理辅助场景（ticket_assist），
     * 避免学生端通过 scene 参数绕过配额与提示词边界；非法场景在查配置与预留配额前直接拦截。
     */
    @Test
    void shouldRejectNonStudentScenesFromStudentChatEndpoint() {
        BusinessException intentEx = assertThrows(BusinessException.class,
                () -> chatService.chat(7L, "火锅", null, AiScene.SEARCH_INTENT.getCode()));
        assertEquals(AiErrorCode.INVALID_INPUT.code(), intentEx.getErrorCode().code());

        BusinessException ticketEx = assertThrows(BusinessException.class,
                () -> chatService.chat(7L, "帮我写工单回复", null, AiScene.TICKET_ASSIST.getCode()));
        assertEquals(AiErrorCode.INVALID_INPUT.code(), ticketEx.getErrorCode().code());

        verify(quotaService, never()).reserve(anyLong(), anyString(), any());
        verifyNoInteractions(chatGateway);
    }

    /** 助手场景把非空画像摘要注入系统指令（模板无占位符时附在末尾），且不污染用户消息。 */
    @Test
    @SuppressWarnings("unchecked")
    void assistantChatInjectsUserProfileIntoSystemMessage() {
        when(userProfileService.resolveProfileSummary(eq(7L), any())).thenReturn("常点窗口：一食堂；常点价格带：10–20元。");
        when(invocationLogService.recordSuccess(
                anyLong(), anyString(), anyString(), anyString(),
                any(), any(AiTokenUsage.class), anyLong())).thenReturn(50L);
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenReturn(new AiChatGateway.Result(answer("可以试试粥"), "ollama", "qwen2.5:1.5b"));

        chatService.chat(7L, "推荐个午饭", "conv-profile", AiScene.ASSISTANT.getCode());

        org.mockito.ArgumentCaptor<List<org.springframework.ai.chat.messages.Message>> captor =
                org.mockito.ArgumentCaptor.forClass(List.class);
        verify(chatGateway).call(captor.capture(), any(AiChatGateway.CallContext.class), anyList());
        String systemText = captor.getValue().getFirst().getText();
        assertTrue(systemText.contains("常点窗口：一食堂"), "系统指令应包含画像摘要: " + systemText);
        assertFalse(captor.getValue().getLast().getText().contains("常点窗口：一食堂"), "用户消息不应混入画像");
    }

    /** 模板声明了 {{profile}} 但用户无画像时，原位清掉占位符而不保留字面量。 */
    @Test
    @SuppressWarnings("unchecked")
    void assistantChatRemovesProfilePlaceholderWhenProfileAbsent() {
        when(promptTemplateService.requireActive(AiScene.ASSISTANT))
                .thenReturn(new AiPromptTemplateService.ActivePrompt("assistant_profile", 4, "你是助手。{{profile}}"));
        when(userProfileService.resolveProfileSummary(eq(7L), any())).thenReturn("");
        when(invocationLogService.recordSuccess(
                anyLong(), anyString(), anyString(), anyString(),
                any(), any(AiTokenUsage.class), anyLong())).thenReturn(51L);
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenReturn(new AiChatGateway.Result(answer("你好"), "ollama", "qwen2.5:1.5b"));

        chatService.chat(7L, "你好", "conv-profile-empty", AiScene.ASSISTANT.getCode());

        org.mockito.ArgumentCaptor<List<org.springframework.ai.chat.messages.Message>> captor =
                org.mockito.ArgumentCaptor.forClass(List.class);
        verify(chatGateway).call(captor.capture(), any(AiChatGateway.CallContext.class), anyList());
        assertFalse(captor.getValue().getFirst().getText().contains("{{profile}}"), "空占位符必须被清理");
    }

    /** 助手场景把召回的非空长期记忆注入系统指令，并声明当轮用户明确表达优先于历史记忆。 */
    @Test
    @SuppressWarnings("unchecked")
    void assistantChatInjectsLongTermMemoryWithCurrentTurnPriority() {
        when(userMemoryService.recall(eq(7L), anyString())).thenReturn(List.of("不吃辣", "不吃香菜"));
        when(invocationLogService.recordSuccess(
                anyLong(), anyString(), anyString(), anyString(),
                any(), any(AiTokenUsage.class), anyLong())).thenReturn(52L);
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenReturn(new AiChatGateway.Result(answer("好的"), "ollama", "qwen2.5:1.5b"));

        chatService.chat(7L, "来一份特辣麻辣烫", "conv-memory", AiScene.ASSISTANT.getCode());

        org.mockito.ArgumentCaptor<List<org.springframework.ai.chat.messages.Message>> captor =
                org.mockito.ArgumentCaptor.forClass(List.class);
        verify(chatGateway).call(captor.capture(), any(AiChatGateway.CallContext.class), anyList());
        String systemText = captor.getValue().getFirst().getText();
        assertTrue(systemText.contains("不吃辣"), "系统指令应包含长期记忆: " + systemText);
        assertTrue(systemText.contains("当轮用户明确表达优先于历史记忆"), "必须声明当轮表达优先: " + systemText);
        assertFalse(captor.getValue().getLast().getText().contains("不吃辣"), "用户消息不应混入长期记忆");
    }
}
