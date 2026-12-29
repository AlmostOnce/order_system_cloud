package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.statistics.mapper.AdminProductRankingMapper;
import com.hbue.ordering.statistics.model.ProductSalesAggregate;
import com.hbue.ordering.statistics.service.StatisticsPreAggregationService;
import com.hbue.ordering.statistics.service.impl.AdminReportSupport.ResolvedScope;
import com.hbue.ordering.statistics.vo.AdminProductRankingVO;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 菜品排行排序口径与金额完整性标记的单元测试。
 *
 * <p>覆盖 sort 白名单解析、非法排序值返回 400、行金额缺失时 amountComplete=false
 * 以及按销售额排序时 grossAmount 透传；不启动 Spring 容器、不连接数据库。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
class AdminProductRankingSortTest {

    /**
     * 区间样本。
     */
    private static final LocalDateTime FROM = LocalDateTime.of(2026, 12, 1, 0, 0);

    /**
     * 区间终点样本。
     */
    private static final LocalDateTime TO = LocalDateTime.of(2026, 12, 2, 0, 0);

    /**
     * 排序参数解析：缺省与 quantity 按份数，amount 按金额，其余拒绝。
     */
    @Test
    void sortParameterFollowsWhitelist() {
        assertFalse(AdminProductRankingServiceImpl.parseSortByAmount(null));
        assertFalse(AdminProductRankingServiceImpl.parseSortByAmount(" "));
        assertFalse(AdminProductRankingServiceImpl.parseSortByAmount("quantity"));
        assertFalse(AdminProductRankingServiceImpl.parseSortByAmount("QUANTITY"));
        assertTrue(AdminProductRankingServiceImpl.parseSortByAmount("amount"));
        assertTrue(AdminProductRankingServiceImpl.parseSortByAmount(" Amount "));
        assertThrows(BusinessException.class, () -> AdminProductRankingServiceImpl.parseSortByAmount("gross"));
    }

    /**
     * 区间存在缺失行金额的明细时 amountComplete=false，并透传每行金额合计。
     */
    @Test
    void missingLineAmountMarksRankingIncomplete() {
        AdminProductRankingMapper mapper = mock(AdminProductRankingMapper.class);
        AdminReportSupport support = mock(AdminReportSupport.class);
        when(support.resolveScope(1L, null, null)).thenReturn(new ResolvedScope(null, Map.of(), null));
        when(mapper.countMissingLineAmount(eq(FROM), eq(TO), any())).thenReturn(2L);

        ProductSalesAggregate row = new ProductSalesAggregate();
        row.setWindowId(3L);
        row.setProductId(12L);
        row.setPaidQuantity(4L);
        row.setGrossAmount(new BigDecimal("48.00"));
        when(mapper.selectProductRanking(eq(FROM), eq(TO), any(), anyInt(), anyBoolean()))
                .thenReturn(List.of(row));

        ProductSalesAggregate nameRow = new ProductSalesAggregate();
        nameRow.setWindowId(3L);
        nameRow.setProductId(12L);
        nameRow.setProductName("番茄炒蛋");
        when(mapper.selectLatestProductNames(eq(FROM), eq(TO), any())).thenReturn(List.of(nameRow));
        when(support.loadWindowNames(any())).thenReturn(Map.of(3L, "三号窗口"));

        AdminProductRankingServiceImpl service = new AdminProductRankingServiceImpl(mapper, support,
                mock(StatisticsPreAggregationService.class), mock(AdminReportCacheService.class));
        AdminProductRankingVO result = service.ranking(1L, null, null, FROM, TO, 20, "amount");

        assertFalse(result.amountComplete());
        assertEquals(1, result.items().size());
        AdminProductRankingVO.Item item = result.items().get(0);
        assertEquals("番茄炒蛋", item.productName());
        assertEquals("三号窗口", item.windowName());
        assertEquals(4L, item.paidQuantity());
        assertEquals(new BigDecimal("48.00"), item.grossAmount());
    }

    /**
     * 范围内没有缺失行金额时 amountComplete=true；没有数据时返回空列表且视为完整。
     */
    @Test
    void completeAmountWithNoRowsIsMarkedComplete() {
        AdminProductRankingMapper mapper = mock(AdminProductRankingMapper.class);
        AdminReportSupport support = mock(AdminReportSupport.class);
        when(support.resolveScope(1L, null, null)).thenReturn(new ResolvedScope(null, Map.of(), null));
        when(mapper.countMissingLineAmount(eq(FROM), eq(TO), any())).thenReturn(0L);
        when(mapper.selectProductRanking(eq(FROM), eq(TO), any(), anyInt(), anyBoolean()))
                .thenReturn(List.of());

        AdminProductRankingServiceImpl service = new AdminProductRankingServiceImpl(mapper, support,
                mock(StatisticsPreAggregationService.class), mock(AdminReportCacheService.class));
        AdminProductRankingVO result = service.ranking(1L, null, null, FROM, TO, 20, null);

        assertTrue(result.amountComplete());
        assertTrue(result.items().isEmpty());
    }
}
