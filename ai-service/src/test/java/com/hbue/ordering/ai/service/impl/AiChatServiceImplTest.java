package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.dto.AiChatResponse;
import com.hbue.ordering.ai.dto.AiMessageOutboxCommand;
import com.hbue.ordering.ai.mapper.AiSceneConfigMapper;
import com.hbue.ordering.ai.model.AiSceneConfigDO;
import com.hbue.ordering.ai.model.AiTokenUsage;
import com.hbue.ordering.ai.service.AiChatGateway;
import com.hbue.ordering.ai.service.AiConcurrencyLimiter;
import com.hbue.ordering.ai.service.AiConversationMemory;
import com.hbue.ordering.ai.service.AiInputGuard;
import com.hbue.ordering.ai.service.AiInvocationLogService;
import com.hbue.ordering.ai.service.AiMessageOutboxService;
import com.hbue.ordering.ai.service.AiToolProvider;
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

        chatService = new AiChatServiceImpl(
                chatGateway, sceneConfigMapper, promptTemplateService, quotaService,
                concurrencyLimiter, metrics, inputGuard, invocationLogService,
                modelCatalog, conversationMemory, outboxService, toolProvider,
                mock(AiMenuCardResolver.class), mock(AiKnowledgeSearchService.class));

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
        when(quotaService.reserve(7L, AiScene.ASSISTANT.getCode())).thenReturn(reservation);
        AiConcurrencyLimiter.Slot slot = mock(AiConcurrencyLimiter.Slot.class);
        when(concurrencyLimiter.acquire(7L)).thenReturn(slot);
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
        when(quotaService.reserve(7L, scene.getCode())).thenReturn(helpReservation);
        var knowledge = mock(AiKnowledgeSearchService.class);
        // 帮助中心必须先确认知识库可用，否则会按 503 提前失败而不是走拒答分支。
        when(knowledge.isAvailable()).thenReturn(true);
        when(knowledge.search("退款规则", null, null, null)).thenReturn(List.of());
        var service = new AiChatServiceImpl(chatGateway, sceneConfigMapper, promptTemplateService, quotaService,
                concurrencyLimiter, metrics, inputGuard, invocationLogService, modelCatalog, conversationMemory,
                outboxService, toolProvider, mock(AiMenuCardResolver.class), knowledge);
        var response = service.chat(7L, "退款规则", "conv-1", scene.getCode());
        assertTrue(response.answer().contains("未在知识库中找到"));
        verify(quotaService).settle(helpReservation, 0);
        verifyNoInteractions(chatGateway);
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
                mock(AiKnowledgeSearchService.class));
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
        verify(quotaService).reserve(7L, AiScene.ASSISTANT.getCode());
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
}
