package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.client.AiCartReadClient;
import com.hbue.ordering.ai.client.AiCouponReadClient;
import com.hbue.ordering.ai.client.AiOrderReadClient;
import com.hbue.ordering.ai.client.AiProductReadClient;
import com.hbue.ordering.ai.client.dto.AiCartView;
import com.hbue.ordering.ai.client.dto.AiCartWindowView;
import com.hbue.ordering.ai.client.dto.AiOrderPageView;
import com.hbue.ordering.ai.client.dto.AiOrderItemView;
import com.hbue.ordering.ai.client.dto.AiOrderSummaryView;
import com.hbue.ordering.ai.client.dto.AiUserCouponView;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.ai.client.dto.AiWindowView;
import com.hbue.ordering.ai.dto.AiVectorSearchHit;
import com.hbue.ordering.ai.dto.AiVectorSearchRequest;
import com.hbue.ordering.ai.dto.AiVectorSearchResponse;
import com.hbue.ordering.ai.service.AiToolCallLogService;
import com.hbue.ordering.ai.service.AiVectorMenuService;
import com.hbue.ordering.ai.service.AiKnowledgeSearchService;
import com.hbue.ordering.ai.support.AiReplyCards;
import com.hbue.ordering.common.response.ApiResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 只读业务工具单元测试。
 *
 * <p>锁定四类边界：参数夹取与结果限条数、越权参数不进入下游请求、下游失败时返回
 * JSON 错误而不是抛出异常、每次执行都记录审计状态与错误码。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
class AiReadOnlyToolsTest {

    private AiOrderReadClient orderReadClient;
    private AiCartReadClient cartReadClient;
    private AiCouponReadClient couponReadClient;
    private AiProductReadClient productReadClient;
    private AiVectorMenuService vectorMenuService;
    /** 知识检索替身，用于验证工具返回的引用。 */
    private AiKnowledgeSearchService knowledgeSearch;
    private AiToolCallLogService toolCallLogService;
    private AiReadOnlyTools tools;
    /** 与工具共享本轮候选，用于验证模型结果与卡片来源一致。 */
    private AiReplyCards cards;

    @BeforeEach
    void setUp() {
        orderReadClient = mock(AiOrderReadClient.class);
        cartReadClient = mock(AiCartReadClient.class);
        couponReadClient = mock(AiCouponReadClient.class);
        productReadClient = mock(AiProductReadClient.class);
        vectorMenuService = mock(AiVectorMenuService.class);
        knowledgeSearch = mock(AiKnowledgeSearchService.class);
        when(knowledgeSearch.isAvailable()).thenReturn(true);
        toolCallLogService = mock(AiToolCallLogService.class);
        cards = new AiReplyCards();
        tools = new AiReadOnlyTools(7L, "assistant", "Bearer token-123",
                orderReadClient, cartReadClient, couponReadClient, productReadClient,
                vectorMenuService, knowledgeSearch, toolCallLogService, cards);
    }

    @Test
    void searchMenuClampsTopKAndTruncatesResult() {
        List<AiVectorSearchHit> hits = new ArrayList<>();
        for (int index = 0; index < 6; index++) {
            hits.add(new AiVectorSearchHit("doc-" + index, "menu_product", "2026-12-21T09:00:00Z",
                    1L, "鸡腿饭" + index, "x".repeat(200), 2L, "米饭", 3L, "一窗口", 4L, "一餐厅",
                    "一楼", new BigDecimal("12.50"), null, 0.76543));
        }
        when(vectorMenuService.searchMenu(any(AiVectorSearchRequest.class)))
                .thenReturn(new AiVectorSearchResponse("鸡腿饭", 5, 0.25, hits));

        String result = tools.searchMenu("  鸡腿饭  ", 99);

        ArgumentCaptor<AiVectorSearchRequest> captor = ArgumentCaptor.forClass(AiVectorSearchRequest.class);
        verify(vectorMenuService).searchMenu(captor.capture());
        assertEquals("鸡腿饭", captor.getValue().getQuery());
        assertEquals(5, captor.getValue().getTopK());
        // 检索替身返回 6 条，工具仍只保留请求的 5 条；描述被截断到 80 个字符，相似度保留 4 位小数。
        assertTrue(result.contains("\"productName\":\"鸡腿饭4\""));
        assertFalse(result.contains("鸡腿饭5"));
        assertFalse(result.contains("x".repeat(81)));
        assertTrue(result.contains("\"score\":0.7654"));
        // 测试数据共用相同定位键，模型收到五条但卡片只保留一条。
        assertEquals(1, cards.snapshot().size());
        assertEquals("鸡腿饭0", cards.snapshot().getFirst().productName());
        assertEquals(80, cards.snapshot().getFirst().description().length());
        verify(toolCallLogService).record(eq(7L), eq("assistant"), eq("searchMenu"),
                eq("query=鸡腿饭, topK=99"), anyLong(), eq("SUCCESS"), eq(""));
    }

    @Test
    void searchMenuRejectsBlankQueryAndMasksPhoneInAudit() {
        String blank = tools.searchMenu("   ", 3);
        assertTrue(blank.contains("\"error\""));
        verify(toolCallLogService).record(anyLong(), anyString(), anyString(), anyString(),
                anyLong(), anyString(), anyString());

        tools.searchMenu("联系13812345678", 2);
        ArgumentCaptor<String> digest = ArgumentCaptor.forClass(String.class);
        verify(toolCallLogService, org.mockito.Mockito.times(2)).record(anyLong(), anyString(), anyString(),
                digest.capture(), anyLong(), anyString(), anyString());
        String phoneDigest = digest.getAllValues().get(1);
        assertFalse(phoneDigest.contains("13812345678"));
        assertTrue(phoneDigest.contains("138****5678"));
    }

    /** 检索失败由工具返回错误结果，本轮不能留下未确认的卡片。 */
    @Test
    void searchMenuFailureDoesNotCollectCards() {
        when(vectorMenuService.searchMenu(any(AiVectorSearchRequest.class)))
                .thenThrow(new IllegalStateException("检索失败"));
        assertTrue(tools.searchMenu("青菜", 3).contains("\"error\""));
        assertTrue(cards.isEmpty());
    }

    @Test
    void getMyRecentOrdersPassesAuthorizationAndLimitsLines() {
        List<AiOrderItemView> items = new ArrayList<>();
        for (int index = 0; index < 8; index++) {
            items.add(new AiOrderItemView("菜品" + index, 1, new BigDecimal("9.90")));
        }
        when(orderReadClient.listMyOrders("Bearer token-123", "all", null, 5))
                .thenReturn(ApiResponse.success(new AiOrderPageView(
                        List.of(new AiOrderSummaryView(11L, "NO-1", 3L, "一窗口",
                                new BigDecimal("20.00"), new BigDecimal("18.00"), "已完成",
                                "2026-12-21T08:00:00", items)), null, false)));

        String result = tools.getMyRecentOrders(99);

        verify(orderReadClient).listMyOrders("Bearer token-123", "all", null, 5);
        assertTrue(result.contains("\"orderNo\":\"NO-1\""));
        assertTrue(result.contains("菜品4"));
        assertFalse(result.contains("菜品5"));
        verify(toolCallLogService).record(eq(7L), eq("assistant"), eq("getMyRecentOrders"),
                eq("limit=99"), anyLong(), eq("SUCCESS"), eq(""));
    }

    @Test
    void cartFailureReturnsErrorJsonAndRecordsFailureCode() {
        when(cartReadClient.getMyCart("Bearer token-123"))
                .thenReturn(ApiResponse.failure(CommonErrorCode.SERVICE_UNAVAILABLE, "busy"));

        String result = tools.getCartSummary();

        assertTrue(result.contains("\"error\""));
        verify(toolCallLogService).record(eq(7L), eq("assistant"), eq("getCartSummary"),
                eq("userId=<current>"), anyLong(), eq("FAILED"), eq("CART_QUERY_FAILED"));
    }

    @Test
    void cartLimitsReturnedItemsToTwenty() {
        List<com.hbue.ordering.ai.client.dto.AiCartItemView> items = new ArrayList<>();
        for (int index = 0; index < 25; index++) {
            items.add(new com.hbue.ordering.ai.client.dto.AiCartItemView("菜" + index, 1,
                    true, true, null, new BigDecimal("5.00"), new BigDecimal("5.00")));
        }
        when(cartReadClient.getMyCart("Bearer token-123"))
                .thenReturn(ApiResponse.success(new AiCartView(
                        List.of(new AiCartWindowView(3L, true, items, new BigDecimal("100.00"))),
                        25, 25, new BigDecimal("125.00"))));

        String result = tools.getCartSummary();

        assertTrue(result.contains("\"productName\":\"菜19\""));
        assertFalse(result.contains("菜20"));
    }

    @Test
    void couponsAreLimitedToTen() {
        List<AiUserCouponView> coupons = new ArrayList<>();
        for (int index = 0; index < 12; index++) {
            coupons.add(new AiUserCouponView((long) index, "券" + index, new BigDecimal("10.00"),
                    new BigDecimal("2.00"), "ALL", "2026-12-31T23:59:59", "UNUSED"));
        }
        when(couponReadClient.listMyCoupons("Bearer token-123")).thenReturn(ApiResponse.success(coupons));

        String result = tools.getMyCoupons();

        assertTrue(result.contains("\"title\":\"券9\""));
        assertFalse(result.contains("券10"));
    }

    @Test
    void openWindowsFiltersClosedAndKeyword() {
        when(productReadClient.listWindows("Bearer token-123")).thenReturn(ApiResponse.success(List.of(
                new AiWindowView(1L, 10L, "一窗口", "川菜", "一楼", 1),
                new AiWindowView(2L, 10L, "二窗口", "清淡", "二楼", 0),
                new AiWindowView(3L, 10L, "三窗口", "清淡汤粉", "一楼", 1))));

        String all = tools.getOpenWindows(null);
        assertTrue(all.contains("一窗口"));
        assertTrue(all.contains("三窗口"));
        assertFalse(all.contains("二窗口"));

        String filtered = tools.getOpenWindows("清淡");
        assertTrue(filtered.contains("三窗口"));
        assertFalse(filtered.contains("一窗口"));
    }

    @Test
    void modelTypeJitterIsNormalizedBeforeBusinessLogic() {
        // 回归：本地小模型会把字符串/整数入参传成对象或字符串，工具须在方法内收敛，
        // 不能让 Jackson 在进入方法体前抛异常（否则工具调用审计也无法记录）。
        when(productReadClient.listWindows("Bearer token-123")).thenReturn(ApiResponse.success(List.of(
                new AiWindowView(1L, 10L, "一窗口", "川菜", "一楼", 1),
                new AiWindowView(3L, 10L, "三窗口", "清淡汤粉", "一楼", 1))));

        // keyword 传成 {"keyword":"清淡"} 对象，须收敛为「清淡」完成过滤。
        String objectKeyword = tools.getOpenWindows(java.util.Map.of("keyword", "清淡"));
        assertTrue(objectKeyword.contains("三窗口"));
        assertFalse(objectKeyword.contains("一窗口"));

        // keyword 传成数组，取首个元素。
        String listKeyword = tools.getOpenWindows(List.of("川菜"));
        assertTrue(listKeyword.contains("一窗口"));
        assertFalse(listKeyword.contains("三窗口"));

        // query 传成对象、topK 传成字符串数字，均须收敛。
        when(vectorMenuService.searchMenu(any(AiVectorSearchRequest.class)))
                .thenReturn(new AiVectorSearchResponse("鸡腿饭", 3, 0.2, List.of()));
        tools.searchMenu(java.util.Map.of("query", "鸡腿饭"), "2");
        ArgumentCaptor<AiVectorSearchRequest> captor = ArgumentCaptor.forClass(AiVectorSearchRequest.class);
        verify(vectorMenuService).searchMenu(captor.capture());
        assertEquals("鸡腿饭", captor.getValue().getQuery());
        assertEquals(2, captor.getValue().getTopK());
    }

    @Test
    void feignFailureIsClassifiedAsDependencyError() {
        when(couponReadClient.listMyCoupons(anyString())).thenThrow(new FeignFailure("timeout"));

        String result = tools.getMyCoupons();

        assertTrue(result.contains("\"error\""));
        verify(toolCallLogService).record(eq(7L), eq("assistant"), eq("getMyCoupons"),
                eq("userId=<current>"), anyLong(), eq("FAILED"), eq("AI_TOOL_DEPENDENCY"));
    }

    @Test
    void providerReturnsEmptyWhenDisabledOrUnauthorized() {
        com.hbue.ordering.ai.config.AiProperties properties = new com.hbue.ordering.ai.config.AiProperties();
        properties.getTools().setEnabled(false);
        AiReadOnlyToolProvider provider = new AiReadOnlyToolProvider(properties,
                orderReadClient, cartReadClient, couponReadClient, productReadClient,
                vectorMenuService, knowledgeSearch, toolCallLogService);
        assertTrue(provider.toolCallbacks(7L, "assistant", "Bearer token-123").isEmpty());
        assertEquals("", provider.systemHint());

        properties.getTools().setEnabled(true);
        assertTrue(provider.toolCallbacks(7L, "assistant", null).isEmpty());
        assertEquals(6, provider.toolCallbacks(7L, "assistant", "Bearer token-123").size());
        assertFalse(provider.systemHint().isBlank());
    }

    /**
     * 类名包含 Feign 的测试异常，用于验证依赖错误归类不依赖特定 Feign 依赖类型。
     */
    private static final class FeignFailure extends RuntimeException {
        private FeignFailure(String message) {
            super(message);
        }
    }
}
