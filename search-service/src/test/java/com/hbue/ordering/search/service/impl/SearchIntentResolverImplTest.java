package com.hbue.ordering.search.service.impl;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.dto.SearchContextTurn;
import com.hbue.ordering.product.api.dto.SearchIntent;
import com.hbue.ordering.product.api.support.TasteTagVocabulary;
import com.hbue.ordering.search.client.AiSearchIntentClient;
import com.hbue.ordering.search.config.SearchHybridProperties;
import com.hbue.ordering.search.service.SearchIntentResolver;
import com.hbue.ordering.common.redis.RedisOperationsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 检索意图解析单元测试。
 *
 * <p>覆盖开关关闭、缓存命中、缓存未命中后调用模型并回写、AI 调用失败与返回非法四类情形，
 * 重点断言「语义链路不可用时搜索仍可用」：除开关关闭外，失败都只降级为无意图，不抛异常。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
class SearchIntentResolverImplTest {

    /**
     * 查询理解客户端桩。
     */
    private AiSearchIntentClient client;

    /**
     * Redis 操作组件桩。
     */
    private RedisOperationsService redis;

    /**
     * 混合检索配置。
     */
    private SearchHybridProperties properties;

    /**
     * JSON 序列化组件。
     */
    private final JsonMapper json = JsonMapper.builder().build();

    /**
     * 被测服务。
     */
    private SearchIntentResolverImpl resolver;

    /**
     * 初始化桩与默认开关状态。
     */
    @BeforeEach
    void setUp() {
        client = mock(AiSearchIntentClient.class);
        redis = mock(RedisOperationsService.class);
        properties = new SearchHybridProperties();
        properties.getHybrid().setIntentEnabled(true);
        resolver = new SearchIntentResolverImpl(client, redis, properties, json);
    }

    /**
     * 查询理解开关关闭时不调用模型，直接按无意图降级。
     */
    @Test
    void skipsModelCallWhenIntentDisabled() {
        properties.getHybrid().setIntentEnabled(false);

        SearchIntentResolver.ResolvedIntent resolved = resolver.resolve("Bearer token", "清淡不辣");

        assertTrue(resolved.degraded());
        assertEquals("INTENT_DISABLED", resolved.degradedReason());
        verifyNoInteractions(client);
    }

    /**
     * 缓存命中时直接复用意图，不再调用模型。
     */
    @Test
    void reusesCachedIntent() {
        SearchIntent cached = new SearchIntent(List.of("清淡"), null, new BigDecimal("15.00"),
                List.of(), List.of(), null, null);
        when(redis.getValue(anyString())).thenReturn(json.writeValueAsString(
                new SearchIntentResolverImpl.CachedIntent(TasteTagVocabulary.VERSION, 3, cached)));

        SearchIntentResolver.ResolvedIntent resolved = resolver.resolve("Bearer token", "清淡不辣");

        assertFalse(resolved.degraded());
        assertEquals(List.of("清淡"), resolved.intent().keywords());
        verifyNoInteractions(client);
    }

    /**
     * 升级前写入的旧缓存 JSON 没有 promptVersion 字段，反序列化后该字段为 null 仍应正常命中。
     */
    @Test
    void reusesLegacyCachedIntentWithoutPromptVersion() {
        SearchIntent cached = new SearchIntent(List.of("清淡"), null, new BigDecimal("15.00"),
                List.of(), List.of(), null, null);
        String legacyJson = "{\"version\":\"" + TasteTagVocabulary.VERSION
                + "\",\"intent\":" + json.writeValueAsString(cached) + "}";
        when(redis.getValue(anyString())).thenReturn(legacyJson);

        SearchIntentResolver.ResolvedIntent resolved = resolver.resolve("Bearer token", "清淡不辣");

        assertFalse(resolved.degraded());
        assertEquals(List.of("清淡"), resolved.intent().keywords());
        verifyNoInteractions(client);
    }

    /**
     * 缓存未命中时调用模型，解析后回写缓存并记录 Prompt 版本号。
     */
    @Test
    void callsModelAndCachesResult() {
        when(redis.getValue(anyString())).thenReturn(null);
        when(client.understand(anyString(), any(AiSearchIntentClient.UnderstandRequest.class)))
                .thenReturn(ApiResponse.success(new AiSearchIntentClient.IntentResponse(
                        new SearchIntent(List.of("清淡"), null, new BigDecimal("15.00"),
                                List.of("FLAVOR:LIGHT"), List.of(), null, null), false, 2)));

        SearchIntentResolver.ResolvedIntent resolved = resolver.resolve("Bearer token", "清淡不辣");

        assertFalse(resolved.degraded());
        assertEquals(new BigDecimal("15.00"), resolved.intent().maxPrice());
        verify(client).understand(anyString(), any(AiSearchIntentClient.UnderstandRequest.class));
        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(redis).setValue(anyString(), payloadCaptor.capture(), any(Duration.class));
        SearchIntentResolverImpl.CachedIntent saved = json.readValue(
                payloadCaptor.getValue(), SearchIntentResolverImpl.CachedIntent.class);
        assertEquals(2, saved.promptVersion());
    }

    /**
     * 模型调用失败时降级为无意图，不影响搜索主链路。
     */
    @Test
    void degradesWhenModelCallFails() {
        when(redis.getValue(anyString())).thenReturn(null);
        when(client.understand(anyString(), any(AiSearchIntentClient.UnderstandRequest.class)))
                .thenThrow(new IllegalStateException("连接失败"));

        SearchIntentResolver.ResolvedIntent resolved = resolver.resolve("Bearer token", "清淡不辣");

        assertTrue(resolved.degraded());
        assertEquals("INTENT_CALL_FAILED", resolved.degradedReason());
        assertTrue(resolved.intent().keywords().isEmpty());
    }

    /**
     * 返回结构非法时按降级处理，不把失败当成「用户没有表达条件」。
     */
    @Test
    void degradesWhenResponseIsInvalid() {
        when(redis.getValue(anyString())).thenReturn(null);
        when(client.understand(anyString(), any(AiSearchIntentClient.UnderstandRequest.class)))
                .thenReturn(ApiResponse.success(null));

        SearchIntentResolver.ResolvedIntent resolved = resolver.resolve("Bearer token", "清淡不辣");

        assertTrue(resolved.degraded());
        assertEquals("INTENT_INVALID_RESPONSE", resolved.degradedReason());
    }

    /**
     * 缓存读取异常时跳过缓存继续解析，不影响本次搜索。
     */
    @Test
    void skipsCacheWhenRedisFails() {
        when(redis.getValue(anyString())).thenThrow(new IllegalStateException("Redis 不可用"));
        when(client.understand(anyString(), any(AiSearchIntentClient.UnderstandRequest.class)))
                .thenReturn(ApiResponse.success(new AiSearchIntentClient.IntentResponse(
                        new SearchIntent(List.of("清淡"), null, null, List.of(), List.of(), null, null), false, null)));

        SearchIntentResolver.ResolvedIntent resolved = resolver.resolve("Bearer token", "清淡不辣");

        assertFalse(resolved.degraded());
        assertEquals(List.of("清淡"), resolved.intent().keywords());
    }

    /**
     * 多轮上下文纳入缓存键摘要：同一追问在不同上下文下使用不同缓存键；模型成功时返回上下文改写句。
     */
    @Test
    void usesContextInCacheKeyAndReturnsRewrittenQuery() {
        when(redis.getValue(anyString())).thenReturn(null);
        when(client.understand(anyString(), any(AiSearchIntentClient.UnderstandRequest.class)))
                .thenReturn(ApiResponse.success(new AiSearchIntentClient.IntentResponse(
                        new SearchIntent(List.of("鸡肉"), null, new BigDecimal("15"),
                                List.of(), List.of(), null, null), false, 3, "15块以内不辣的鸡肉 再来点")));
        List<SearchContextTurn> context = List.of(new SearchContextTurn("15块以内不辣的鸡肉",
                new SearchIntent(List.of("鸡肉", "不辣"), null, new BigDecimal("15"),
                        List.of("SPICE:NONE"), List.of(), null, null)));

        SearchIntentResolver.ResolvedIntent multi = resolver.resolve("Bearer token", "再来点", context);
        resolver.resolve("Bearer token", "再来点");

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(redis, org.mockito.Mockito.atLeast(2)).getValue(keyCaptor.capture());
        List<String> keys = keyCaptor.getAllValues();
        assertTrue(!keys.get(0).equals(keys.get(keys.size() - 1)), "有上下文与无上下文的缓存键必须隔离");
        assertEquals(new BigDecimal("15.00"), multi.intent().maxPrice());
        assertEquals("15块以内不辣的鸡肉 再来点", multi.rewrittenQuery());
    }

    /**
     * 多轮追问在模型服务不可用时降级继承上一轮已确认的槽位与关键词，而不是退化成无意义空意图。
     */
    @Test
    void mergesContextSlotsOnDegradedFallback() {
        when(redis.getValue(anyString())).thenReturn(null);
        when(client.understand(anyString(), any(AiSearchIntentClient.UnderstandRequest.class)))
                .thenThrow(new IllegalStateException("连接失败"));
        List<SearchContextTurn> context = List.of(new SearchContextTurn("15块以内不辣的鸡肉",
                new SearchIntent(List.of("鸡肉", "不辣"), null, new BigDecimal("15"),
                        List.of("SPICE:NONE"), List.of(), null, null)));

        SearchIntentResolver.ResolvedIntent resolved = resolver.resolve("Bearer token", "再便宜点", context);

        assertTrue(resolved.degraded());
        assertEquals("INTENT_CALL_FAILED", resolved.degradedReason());
        assertEquals(new BigDecimal("15.00"), resolved.intent().maxPrice());
        assertTrue(resolved.intent().keywords().contains("鸡肉"));
    }
}
