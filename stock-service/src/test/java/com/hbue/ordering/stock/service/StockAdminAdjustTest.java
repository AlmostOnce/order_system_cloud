package com.hbue.ordering.stock.service;

import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.stock.api.dto.StockAdminAdjustRequest;
import com.hbue.ordering.stock.api.dto.StockAdjustMode;
import com.hbue.ordering.stock.api.vo.StockVO;
import com.hbue.ordering.stock.mapper.StockFlowMapper;
import com.hbue.ordering.stock.mapper.StockMapper;
import com.hbue.ordering.stock.messaging.StockEventOutboxWriter;
import com.hbue.ordering.stock.model.StockDO;
import com.hbue.ordering.stock.model.StockFlowDO;
import com.hbue.ordering.stock.service.impl.StockServiceImpl;
import com.hbue.ordering.stock.support.StockFlowTypes;
import com.hbue.ordering.stock.support.StockRedisScript;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * 管理端库存调整业务规则单元测试。
 *
 * <p>覆盖已有库存行的 SET/DELTA、首次初始化、幂等返回、负数结果拒绝与流水/事件/快照边界；
 * 不启动 Spring 容器与数据库。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@ExtendWith(MockitoExtension.class)
class StockAdminAdjustTest {

    /** 档口 ID。 */
    private static final Long WINDOW_ID = 1001L;

    /** 菜品 ID。 */
    private static final Long PRODUCT_ID = 2001L;

    /** 库存记录 ID。 */
    private static final Long STOCK_ID = 3001L;

    /** 幂等键。 */
    private static final String REQUEST_ID = "req-20261230-001";

    @Mock
    private StockMapper stockMapper;

    @Mock
    private StockFlowMapper stockFlowMapper;

    @Mock
    private StockRedisScript stockRedisScript;

    @Mock
    private StockEventOutboxWriter stockEventOutboxWriter;

    private StockServiceImpl stockService;

    @BeforeEach
    void setUp() {
        stockService = new StockServiceImpl(
                stockMapper, stockFlowMapper, stockRedisScript, stockEventOutboxWriter
        );
    }

    @Test
    @DisplayName("SET 调整：更新可售数量、写 ADMIN_ADJUST 流水并发布事件")
    void setExistingStock() {
        when(stockMapper.selectByWindowProductForUpdate(WINDOW_ID, PRODUCT_ID))
                .thenReturn(stock(10, 10, 2));
        when(stockFlowMapper.selectByBiz(StockFlowTypes.ADMIN_ADJUST, REQUEST_ID, STOCK_ID))
                .thenReturn(null);
        when(stockMapper.updateAdminAvailable(STOCK_ID, 2, 3)).thenReturn(1);
        when(stockFlowMapper.insert(any(StockFlowDO.class))).thenReturn(1);

        StockVO result = stockService.adjust(WINDOW_ID, PRODUCT_ID, request(StockAdjustMode.SET, 3, REQUEST_ID));

        assertEquals(3, result.getAvailableQty());
        assertEquals(10, result.getTotalQty());
        verify(stockMapper).updateAdminAvailable(STOCK_ID, 2, 3);
        ArgumentCaptor<StockFlowDO> flowCaptor = ArgumentCaptor.forClass(StockFlowDO.class);
        verify(stockFlowMapper).insert(flowCaptor.capture());
        StockFlowDO flow = flowCaptor.getValue();
        assertEquals(StockFlowTypes.ADMIN_ADJUST, flow.getBizType());
        assertEquals(REQUEST_ID, flow.getBizRef());
        assertEquals(-7, flow.getChangeQty());
        assertEquals(10, flow.getBeforeQty());
        assertEquals(3, flow.getAfterQty());
        assertEquals(9001L, flow.getOperatorId());
        assertEquals("售罄", flow.getRemark());
        verify(stockEventOutboxWriter).write(flow, 3, 3);
        verify(stockRedisScript).resetSnapshot(WINDOW_ID, PRODUCT_ID, 3);
    }

    @Test
    @DisplayName("DELTA 调整：在当前可售数量上补货并保持总量基线")
    void deltaExistingStock() {
        when(stockMapper.selectByWindowProductForUpdate(WINDOW_ID, PRODUCT_ID))
                .thenReturn(stock(5, 10, 0));
        when(stockFlowMapper.selectByBiz(StockFlowTypes.ADMIN_ADJUST, REQUEST_ID, STOCK_ID))
                .thenReturn(null);
        when(stockMapper.updateAdminAvailable(STOCK_ID, 0, 8)).thenReturn(1);
        when(stockFlowMapper.insert(any(StockFlowDO.class))).thenReturn(1);

        StockVO result = stockService.adjust(WINDOW_ID, PRODUCT_ID, request(StockAdjustMode.DELTA, 3, REQUEST_ID));

        assertEquals(8, result.getAvailableQty());
        assertEquals(10, result.getTotalQty());
        ArgumentCaptor<StockFlowDO> flowCaptor = ArgumentCaptor.forClass(StockFlowDO.class);
        verify(stockFlowMapper).insert(flowCaptor.capture());
        assertEquals(3, flowCaptor.getValue().getChangeQty());
        assertEquals(5, flowCaptor.getValue().getBeforeQty());
        assertEquals(8, flowCaptor.getValue().getAfterQty());
    }

    @Test
    @DisplayName("首次设置：未配置库存时初始化主表基线并写零变动初始化流水")
    void initializeStockWhenMissing() {
        when(stockMapper.selectByWindowProductForUpdate(WINDOW_ID, PRODUCT_ID)).thenReturn(null);
        doAnswer(invocation -> {
            StockDO inserted = invocation.getArgument(0);
            inserted.setStockId(STOCK_ID);
            return 1;
        }).when(stockMapper).insert(any(StockDO.class));
        when(stockFlowMapper.insert(any(StockFlowDO.class))).thenReturn(1);

        StockVO result = stockService.adjust(WINDOW_ID, PRODUCT_ID, request(StockAdjustMode.SET, 20, REQUEST_ID));

        assertEquals(STOCK_ID, result.getStockId());
        assertEquals(20, result.getAvailableQty());
        assertEquals(20, result.getTotalQty());
        ArgumentCaptor<StockDO> stockCaptor = ArgumentCaptor.forClass(StockDO.class);
        verify(stockMapper).insert(stockCaptor.capture());
        assertEquals(20, stockCaptor.getValue().getTotalQty());
        assertEquals(20, stockCaptor.getValue().getAvailableQty());
        assertEquals(1, stockCaptor.getValue().getVersion());
        ArgumentCaptor<StockFlowDO> flowCaptor = ArgumentCaptor.forClass(StockFlowDO.class);
        verify(stockFlowMapper).insert(flowCaptor.capture());
        StockFlowDO flow = flowCaptor.getValue();
        assertEquals(StockFlowTypes.ADMIN_ADJUST, flow.getBizType());
        assertEquals(0, flow.getChangeQty());
        assertEquals(0, flow.getBeforeQty());
        assertEquals(20, flow.getAfterQty());
        verify(stockMapper, never()).updateAdminAvailable(anyLong(), anyInt(), anyInt());
        verify(stockEventOutboxWriter).write(flow, 1, 20);
        verify(stockRedisScript).resetSnapshot(WINDOW_ID, PRODUCT_ID, 20);
        verify(stockFlowMapper, never()).selectByBiz(anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("幂等：同一 requestId 重复提交返回首次调整结果且不重复写流水")
    void idempotentWhenFlowExists() {
        when(stockMapper.selectByWindowProductForUpdate(WINDOW_ID, PRODUCT_ID))
                .thenReturn(stock(15, 10, 4));
        StockFlowDO existing = new StockFlowDO();
        existing.setAfterQty(12);
        when(stockFlowMapper.selectByBiz(StockFlowTypes.ADMIN_ADJUST, REQUEST_ID, STOCK_ID))
                .thenReturn(existing);

        StockVO result = stockService.adjust(WINDOW_ID, PRODUCT_ID, request(StockAdjustMode.DELTA, 3, REQUEST_ID));

        assertEquals(12, result.getAvailableQty());
        assertEquals(10, result.getTotalQty());
        verify(stockMapper, never()).updateAdminAvailable(anyLong(), anyInt(), anyInt());
        verify(stockFlowMapper, never()).insert(any(StockFlowDO.class));
        verify(stockEventOutboxWriter, never()).write(any(StockFlowDO.class), anyInt(), anyInt());
    }

    @Test
    @DisplayName("负数结果：DELTA 扣减超过可售数量时拒绝且不写库")
    void rejectNegativeResult() {
        when(stockMapper.selectByWindowProductForUpdate(WINDOW_ID, PRODUCT_ID))
                .thenReturn(stock(2, 10, 0));
        when(stockFlowMapper.selectByBiz(StockFlowTypes.ADMIN_ADJUST, REQUEST_ID, STOCK_ID))
                .thenReturn(null);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> stockService.adjust(WINDOW_ID, PRODUCT_ID, request(StockAdjustMode.DELTA, -3, REQUEST_ID)));

        assertTrue(exception.getMessage().contains("不能小于 0"));
        verify(stockMapper, never()).updateAdminAvailable(anyLong(), anyInt(), anyInt());
        verify(stockFlowMapper, never()).insert(any(StockFlowDO.class));
    }

    @Test
    @DisplayName("参数校验：SET 负数与非法幂等键直接拒绝")
    void rejectInvalidRequest() {
        BusinessException setNegative = assertThrows(BusinessException.class,
                () -> stockService.adjust(WINDOW_ID, PRODUCT_ID, request(StockAdjustMode.SET, -1, REQUEST_ID)));
        assertTrue(setNegative.getMessage().contains("不能小于 0"));

        BusinessException badKey = assertThrows(BusinessException.class,
                () -> stockService.adjust(WINDOW_ID, PRODUCT_ID, request(StockAdjustMode.SET, 1, "bad key!")));
        assertTrue(badKey.getMessage().contains("幂等键"));
        verifyNoInteractions(stockMapper);
    }

    private StockDO stock(int availableQty, int totalQty, int version) {
        StockDO stock = new StockDO();
        stock.setStockId(STOCK_ID);
        stock.setWindowId(WINDOW_ID);
        stock.setProductId(PRODUCT_ID);
        stock.setTotalQty(totalQty);
        stock.setAvailableQty(availableQty);
        stock.setVersion(version);
        stock.setIsDeleted(0);
        return stock;
    }

    private StockAdminAdjustRequest request(StockAdjustMode mode, int quantity, String requestId) {
        return StockAdminAdjustRequest.builder()
                .mode(mode)
                .quantity(quantity)
                .reason("售罄")
                .requestId(requestId)
                .operatorId(9001L)
                .build();
    }
}
