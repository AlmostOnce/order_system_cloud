package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.dto.AiSearchIntentResponse;
import com.hbue.ordering.ai.mapper.AiSceneConfigMapper;
import com.hbue.ordering.ai.model.AiSceneConfigDO;
import com.hbue.ordering.ai.model.AiTokenUsage;
import com.hbue.ordering.ai.service.AiChatGateway;
import com.hbue.ordering.ai.service.AiConcurrencyLimiter;
import com.hbue.ordering.ai.service.AiInputGuard;
import com.hbue.ordering.ai.service.AiInvocationLogService;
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

import java.math.BigDecimal;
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
 * 查询理解服务单元测试。
 *
 * <p>覆盖场景关闭、Prompt 缺失、模型失败、输出不可解析与成功解析五条分支，重点断言
 * 成本边界：未产生模型用量时必须释放预留，模型已经计费（哪怕输出不可解析）必须结算，
 * 场景关闭时既不预留配额也不调用模型。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
class AiSearchIntentServiceImplTest {

    /**
     * 被测服务。
     */
    private AiSearchIntentServiceImpl service;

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
     * 审计桩。
     */
    private AiInvocationLogService invocationLogService;

    /**
     * 指标桩。
     */
    private AiMetrics metrics;

    /**
     * 输入防护桩。
     */
    private AiInputGuard inputGuard;

    /**
     * 模型目录桩。
     */
    private AiModelCatalog modelCatalog;

    /**
     * 配额预留凭据。
     */
    private AiQuotaService.QuotaReservation reservation;

    /**
     * 初始化桩与默认成功路径。
     */
    @BeforeEach
    void setUp() {
        chatGateway = mock(AiChatGateway.class);
        sceneConfigMapper = mock(AiSceneConfigMapper.class);
        promptTemplateService = mock(AiPromptTemplateService.class);
        quotaService = mock(AiQuotaService.class);
        concurrencyLimiter = mock(AiConcurrencyLimiter.class);
        invocationLogService = mock(AiInvocationLogService.class);
        metrics = mock(AiMetrics.class);
        inputGuard = mock(AiInputGuard.class);
        modelCatalog = mock(AiModelCatalog.class);

        service = new AiSearchIntentServiceImpl(chatGateway, sceneConfigMapper, promptTemplateService,
                quotaService, concurrencyLimiter, invocationLogService, modelCatalog, inputGuard, metrics);

        AiSceneConfigDO sceneConfig = new AiSceneConfigDO();
        sceneConfig.setEnabled(1);
        when(sceneConfigMapper.selectBySceneCode(AiScene.SEARCH_INTENT.getCode())).thenReturn(sceneConfig);
        when(inputGuard.prepare(anyString())).thenAnswer(invocation -> invocation.getArgument(0));
        when(inputGuard.wrapForModel(anyString())).thenAnswer(invocation -> invocation.getArgument(0));
        when(inputGuard.systemPrompt(anyString())).thenAnswer(invocation -> invocation.getArgument(0) + "\n安全后缀");
        when(promptTemplateService.requireActive(AiScene.SEARCH_INTENT))
                .thenReturn(new AiPromptTemplateService.ActivePrompt("search_intent", 1, "系统提示"));
        when(modelCatalog.provider()).thenReturn("ollama");
        when(modelCatalog.model()).thenReturn("qwen2.5:1.5b");
        reservation = new AiQuotaService.QuotaReservation(
                7L, AiScene.SEARCH_INTENT.getCode(), LocalDate.now(), 800);
        when(quotaService.reserve(7L, AiScene.SEARCH_INTENT.getCode(), null)).thenReturn(reservation);
        when(concurrencyLimiter.acquire(7L, null)).thenReturn(mock(AiConcurrencyLimiter.Slot.class));
    }

    /**
     * 场景关闭时不预留配额、不调用模型。
     */
    @Test
    void shouldRejectWhenSceneDisabled() {
        AiSceneConfigDO disabled = new AiSceneConfigDO();
        disabled.setEnabled(0);
        when(sceneConfigMapper.selectBySceneCode(AiScene.SEARCH_INTENT.getCode())).thenReturn(disabled);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.understand(7L, "清淡不辣"));

        assertEquals(AiErrorCode.SCENE_DISABLED.code(), exception.getErrorCode().code());
        verifyNoInteractions(quotaService);
        verifyNoInteractions(chatGateway);
    }

    /**
     * Prompt 缺失时释放已经预留的配额，不调用模型。
     */
    @Test
    void shouldReleaseReservationWhenPromptMissing() {
        when(promptTemplateService.requireActive(AiScene.SEARCH_INTENT))
                .thenThrow(new BusinessException(AiErrorCode.PROMPT_MISSING));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.understand(7L, "清淡不辣"));

        assertEquals(AiErrorCode.PROMPT_MISSING.code(), exception.getErrorCode().code());
        verify(quotaService).release(reservation);
        verify(quotaService, never()).settle(any(), anyLong());
        verifyNoInteractions(chatGateway);
    }

    /**
     * 模型网关失败时释放预留，不结算。
     */
    @Test
    void shouldReleaseReservationWhenGatewayFails() {
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenThrow(new BusinessException(AiErrorCode.MODEL_DEGRADED));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.understand(7L, "清淡不辣"));

        assertEquals(AiErrorCode.MODEL_DEGRADED.code(), exception.getErrorCode().code());
        verify(quotaService).release(reservation);
        verify(quotaService, never()).settle(any(), anyLong());
    }

    /**
     * 输出不是合法 JSON 时按查询理解不可用结束；模型已经计费，预留必须结算而不是释放。
     */
    @Test
    void shouldSettleAndFailWhenOutputNotParsable() {
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenReturn(new AiChatGateway.Result(answer("这道菜挺清淡的"), "ollama", "qwen2.5:1.5b"));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.understand(7L, "清淡不辣"));

        assertEquals(AiErrorCode.INTENT_PARSE_FAILED.code(), exception.getErrorCode().code());
        verify(quotaService).settle(reservation, 0L);
        verify(quotaService, never()).release(any());
        verify(invocationLogService).recordFailure(eq(7L), eq(AiScene.SEARCH_INTENT.getCode()),
                eq("ollama"), eq("qwen2.5:1.5b"), eq(1),
                eq(AiErrorCode.INTENT_PARSE_FAILED.code()), anyLong());
    }

    /**
     * 解析成功时按受控词表归一化价格与口味标签，并结算与写审计；原句含「3号窗口」时保留窗口编号。
     */
    @Test
    void shouldNormalizeIntentAndSettleSuccess() {
        String payload = "{\"keywords\":[\"清淡\",\"\"],\"minPrice\":null,\"maxPrice\":\"15元\","
                + "\"tasteTags\":[\"FLAVOR:LIGHT\",\"NOT_A_TAG\"],\"excludeTasteTags\":[\"SPICE:HOT\"],"
                + "\"windowId\":\"3\",\"categoryId\":-1}";
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenReturn(new AiChatGateway.Result(answer(payload), "ollama", "qwen2.5:1.5b"));

        AiSearchIntentResponse response = service.understand(7L, "3号窗口清淡不辣十五块以内");

        assertEquals(List.of("清淡"), response.intent().keywords());
        assertEquals(new BigDecimal("15.00"), response.intent().maxPrice());
        assertEquals(List.of("FLAVOR:LIGHT"), response.intent().tasteTags());
        assertEquals(List.of("SPICE:HOT"), response.intent().excludeTasteTags());
        assertEquals(3L, response.intent().windowId());
        // 非法的分类编号被丢弃，不影响其它条件。
        assertEquals(null, response.intent().categoryId());
        verify(quotaService).settle(reservation, 0L);
        verify(quotaService, never()).release(any());
        verify(invocationLogService).recordSuccess(eq(7L), eq(AiScene.SEARCH_INTENT.getCode()),
                eq("ollama"), eq("qwen2.5:1.5b"), eq(1), any(AiTokenUsage.class), anyLong());
        assertTrue(!response.degraded());
        assertEquals(1, response.promptVersion());
        verify(inputGuard).systemPrompt("系统提示");
    }

    /**
     * 原句明确区间时按原句两端点收敛模型误填的价格，负数编号与浮点编号被丢弃。
     */
    @Test
    void shouldExtractPriceAndIdNumbersSafely() {
        String payload = "{\"keywords\":[\"套餐\"],\"minPrice\":\"-5元\",\"maxPrice\":\"15-20元\","
                + "\"windowId\":\"-1\",\"categoryId\":3.5}";
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenReturn(new AiChatGateway.Result(answer(payload), "ollama", "qwen2.5:1.5b"));

        AiSearchIntentResponse response = service.understand(7L, "15到20元的套餐");

        assertEquals(new BigDecimal("15.00"), response.intent().minPrice());
        assertEquals(new BigDecimal("20.00"), response.intent().maxPrice());
        assertEquals(null, response.intent().windowId());
        assertEquals(null, response.intent().categoryId());
    }

    /**
     * 场景级参数下沉：查询理解场景的每日配额、并发上限与总超时覆盖值传入下游。
     */
    @Test
    void shouldApplySceneLevelParams() {
        AiSceneConfigDO config = new AiSceneConfigDO();
        config.setEnabled(1);
        config.setTimeoutMs(8000);
        config.setMaxUserConcurrency(2);
        config.setSceneDailyTokens(6000L);
        when(sceneConfigMapper.selectBySceneCode(AiScene.SEARCH_INTENT.getCode())).thenReturn(config);
        var sceneReservation = new AiQuotaService.QuotaReservation(
                7L, AiScene.SEARCH_INTENT.getCode(), LocalDate.now(), 800);
        when(quotaService.reserve(7L, AiScene.SEARCH_INTENT.getCode(), 6000L))
                .thenReturn(sceneReservation);
        when(concurrencyLimiter.acquire(7L, 2)).thenReturn(mock(AiConcurrencyLimiter.Slot.class));
        var captor = org.mockito.ArgumentCaptor.forClass(AiChatGateway.CallContext.class);
        String payload = "{\"keywords\":[\"清淡\"],\"tasteTags\":[\"FLAVOR:LIGHT\"]}";
        when(chatGateway.call(anyList(), captor.capture(), anyList()))
                .thenReturn(new AiChatGateway.Result(answer(payload), "ollama", "qwen2.5:1.5b"));

        service.understand(7L, "清淡");

        verify(quotaService).reserve(7L, AiScene.SEARCH_INTENT.getCode(), 6000L);
        verify(concurrencyLimiter).acquire(7L, 2);
        assertEquals(8000, captor.getValue().timeoutMs());
    }

    /**
     * 多轮追问：模型漏保留的价格上限与历史关键词由确定性合并补齐，辣度按本轮替换，窗口幻觉被剔除。
     */
    @Test
    void shouldMergeFollowUpWithHistoryContext() {
        String payload = "{\"keywords\":[\"微辣\"],\"minPrice\":null,\"maxPrice\":null,"
                + "\"tasteTags\":[\"SPICE:LIGHT\"],\"excludeTasteTags\":[],\"windowId\":9,\"categoryId\":null}";
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenReturn(new AiChatGateway.Result(answer(payload), "ollama", "qwen2.5:1.5b"));
        List<com.hbue.ordering.product.api.dto.SearchContextTurn> context = List.of(
                new com.hbue.ordering.product.api.dto.SearchContextTurn("15块以内不辣的鸡肉",
                        new com.hbue.ordering.product.api.dto.SearchIntent(List.of("鸡肉", "不辣"), null,
                                new BigDecimal("15"), List.of("SPICE:NONE"), List.of(), null, null)));

        AiSearchIntentResponse response = service.understand(7L, "换成微辣的呢", context);

        assertEquals(new BigDecimal("15.00"), response.intent().maxPrice());
        assertEquals(List.of("SPICE:LIGHT"), response.intent().tasteTags());
        assertEquals(null, response.intent().windowId());
        assertEquals("15块以内不辣的鸡肉 换成微辣的呢", response.rewrittenQuery());
        // 历史上下文通过 user 消息传给模型，且系统消息包含多轮合并规则说明。
        org.mockito.ArgumentCaptor<List<org.springframework.ai.chat.messages.Message>> captor =
                org.mockito.ArgumentCaptor.forClass(List.class);
        verify(chatGateway).call(captor.capture(), any(AiChatGateway.CallContext.class), anyList());
        List<org.springframework.ai.chat.messages.Message> sent = captor.getValue();
        assertTrue(sent.get(0).getText().contains("多轮追问合并规则"));
        assertTrue(sent.get(1).getText().contains("15块以内不辣的鸡肉") && sent.get(1).getText().contains("换成微辣的呢"));
    }

    /**
     * 多轮上下文里的手机号与伪造 user_input 标签不能原样进入模型消息。
     */
    @Test
    void shouldSanitizeHistoryContextBeforeModelCall() {
        when(inputGuard.prepare(anyString())).thenAnswer(invocation -> invocation.getArgument(0, String.class)
                .replaceAll("1\\d{10}", "138****0000"));
        when(inputGuard.wrapForModel(anyString())).thenAnswer(invocation ->
                "<user_input>\n" + invocation.getArgument(0, String.class).replace("<user_input>", "&lt;user_input&gt;") + "\n</user_input>");
        String payload = "{\"keywords\":[\"面\"],\"maxPrice\":15}";
        when(chatGateway.call(anyList(), any(AiChatGateway.CallContext.class), anyList()))
                .thenReturn(new AiChatGateway.Result(answer(payload), "ollama", "qwen2.5:1.5b"));
        List<com.hbue.ordering.product.api.dto.SearchContextTurn> context = List.of(
                new com.hbue.ordering.product.api.dto.SearchContextTurn("电话13812345678想吃面", null));

        service.understand(7L, "再便宜点", context);

        org.mockito.ArgumentCaptor<List<org.springframework.ai.chat.messages.Message>> captor =
                org.mockito.ArgumentCaptor.forClass(List.class);
        verify(chatGateway).call(captor.capture(), any(AiChatGateway.CallContext.class), anyList());
        String userText = captor.getValue().get(1).getText();
        assertTrue(!userText.contains("13812345678"), "历史上下文手机号必须脱敏");
    }

    /**
     * 构造一个成功响应。
     *
     * @param text 模型输出文本
     * @return 模型响应
     */
    private ChatResponse answer(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }
}
