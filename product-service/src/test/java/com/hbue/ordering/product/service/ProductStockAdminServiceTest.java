package com.hbue.ordering.product.service;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.scope.DataScopeService;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.dto.request.ProductStockAdjustRequest;
import com.hbue.ordering.product.mapper.DiningWindowMapper;
import com.hbue.ordering.product.mapper.ProductMapper;
import com.hbue.ordering.product.model.DiningWindowDO;
import com.hbue.ordering.product.model.ProductDO;
import com.hbue.ordering.product.service.impl.ProductStockAdminServiceImpl;
import com.hbue.ordering.product.vo.ProductAdminStockVO;
import com.hbue.ordering.stock.api.client.StockAdminClient;
import com.hbue.ordering.stock.api.client.StockServiceClient;
import com.hbue.ordering.stock.api.dto.StockAdminAdjustRequest;
import com.hbue.ordering.stock.api.dto.StockAdjustMode;
import com.hbue.ordering.stock.api.vo.StockVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 管理端菜品库存服务单元测试。
 *
 * <p>覆盖窗口范围校验、菜品种类合并、库存服务失败关闭以及调整时操作者透传与业务错误映射。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@ExtendWith(MockitoExtension.class)
class ProductStockAdminServiceTest {

    private static final Long OPERATOR_ID = 9001L;
    private static final Long WINDOW_ID = 1L;
    private static final Long PRODUCT_ID = 101L;

    @Mock
    private DiningWindowMapper diningWindowMapper;

    @Mock
    private ProductMapper productMapper;

    @Mock
    private DataScopeService dataScopeService;

    @Mock
    private StockServiceClient stockServiceClient;

    @Mock
    private StockAdminClient stockAdminClient;

    private ProductStockAdminService service;

    @BeforeEach
    void setUp() {
        service = new ProductStockAdminServiceImpl(
                diningWindowMapper, productMapper, dataScopeService,
                stockServiceClient, stockAdminClient, "internal-test"
        );
    }

    @Test
    @DisplayName("列表：合并菜品与库存，未配置库存标记 configured=false")
    void listWindowStocksMergesConfiguredAndUnconfigured() {
        when(diningWindowMapper.selectById(WINDOW_ID)).thenReturn(new DiningWindowDO());
        when(productMapper.selectList(any())).thenReturn(List.of(product(PRODUCT_ID, "牛肉面"), product(102L, "豆浆")));
        when(stockServiceClient.getWindowStocks(WINDOW_ID, "internal-test"))
                .thenReturn(ApiResponse.success(List.of(stock(PRODUCT_ID, 5, 10))));

        List<ProductAdminStockVO> result = service.listWindowStocks(OPERATOR_ID, WINDOW_ID);

        verify(dataScopeService).checkWindowAccess(OPERATOR_ID, WINDOW_ID);
        assertEquals(2, result.size());
        assertEquals(new ProductAdminStockVO(PRODUCT_ID, WINDOW_ID, "牛肉面", 1, 11L, 10, 5, true), result.get(0));
        assertFalse(result.get(1).configured());
        assertNull(result.get(1).availableQty());
    }

    @Test
    @DisplayName("列表：库存服务失败时按服务不可用拒绝，不误报零库存")
    void listFailsClosedWhenStockUnavailable() {
        when(diningWindowMapper.selectById(WINDOW_ID)).thenReturn(new DiningWindowDO());
        when(productMapper.selectList(any())).thenReturn(List.of(product(PRODUCT_ID, "牛肉面")));
        when(stockServiceClient.getWindowStocks(WINDOW_ID, "internal-test"))
                .thenReturn(ApiResponse.failure(CommonErrorCode.SERVICE_UNAVAILABLE, "不可用"));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.listWindowStocks(OPERATOR_ID, WINDOW_ID));
        assertEquals(CommonErrorCode.SERVICE_UNAVAILABLE.code(), exception.getErrorCode().code());
    }

    @Test
    @DisplayName("列表：跨窗口范围校验失败时不访问数据库与库存服务")
    void listRejectsOutOfScopeWindow() {
        doThrow(new BusinessException(CommonErrorCode.FORBIDDEN, "越权"))
                .when(dataScopeService).checkWindowAccess(OPERATOR_ID, WINDOW_ID);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.listWindowStocks(OPERATOR_ID, WINDOW_ID));
        assertEquals(CommonErrorCode.FORBIDDEN.code(), exception.getErrorCode().code());
        verifyNoInteractions(diningWindowMapper, productMapper, stockServiceClient);
    }

    @Test
    @DisplayName("调整：透传 JWT 操作者与幂等键，并返回调整后的库存")
    void adjustPassesOperatorAndReturnsStock() {
        when(diningWindowMapper.selectById(WINDOW_ID)).thenReturn(new DiningWindowDO());
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(product(PRODUCT_ID, "牛肉面"));
        when(stockAdminClient.adjustStock(eq(WINDOW_ID), eq(PRODUCT_ID), eq("internal-test"), any()))
                .thenReturn(ApiResponse.success(stock(PRODUCT_ID, 0, 10)));

        ProductAdminStockVO result = service.adjustStock(OPERATOR_ID, WINDOW_ID, PRODUCT_ID, adjustRequest());

        ArgumentCaptor<StockAdminAdjustRequest> captor = ArgumentCaptor.forClass(StockAdminAdjustRequest.class);
        verify(stockAdminClient).adjustStock(eq(WINDOW_ID), eq(PRODUCT_ID), eq("internal-test"), captor.capture());
        assertEquals(OPERATOR_ID, captor.getValue().getOperatorId());
        assertEquals(StockAdjustMode.SET, captor.getValue().getMode());
        assertEquals(0, result.availableQty());
        assertTrue(result.configured());
    }

    @Test
    @DisplayName("调整：菜品不属于目标窗口时拒绝且不调用库存服务")
    void adjustRejectsProductFromOtherWindow() {
        when(diningWindowMapper.selectById(WINDOW_ID)).thenReturn(new DiningWindowDO());
        ProductDO foreign = product(PRODUCT_ID, "牛肉面");
        foreign.setWindowId(2L);
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(foreign);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.adjustStock(OPERATOR_ID, WINDOW_ID, PRODUCT_ID, adjustRequest()));
        assertEquals(CommonErrorCode.NOT_FOUND.code(), exception.getErrorCode().code());
        verifyNoInteractions(stockAdminClient);
    }

    @Test
    @DisplayName("调整：库存服务业务失败保留原始提示与冲突类型")
    void adjustMapsRemoteBusinessFailure() {
        when(diningWindowMapper.selectById(WINDOW_ID)).thenReturn(new DiningWindowDO());
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(product(PRODUCT_ID, "牛肉面"));
        when(stockAdminClient.adjustStock(anyLong(), anyLong(), anyString(), any()))
                .thenReturn(ApiResponse.failure(CommonErrorCode.CONFLICT, "调整后的可售库存不能小于 0"));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.adjustStock(OPERATOR_ID, WINDOW_ID, PRODUCT_ID, adjustRequest()));
        assertEquals(CommonErrorCode.CONFLICT.code(), exception.getErrorCode().code());
        assertEquals("调整后的可售库存不能小于 0", exception.getMessage());
    }

    private ProductDO product(Long productId, String name) {
        ProductDO product = new ProductDO();
        product.setProductId(productId);
        product.setWindowId(WINDOW_ID);
        product.setProductName(name);
        product.setSaleStatus(1);
        return product;
    }

    private StockVO stock(Long productId, int availableQty, int totalQty) {
        return StockVO.builder()
                .stockId(11L)
                .windowId(WINDOW_ID)
                .productId(productId)
                .totalQty(totalQty)
                .availableQty(availableQty)
                .build();
    }

    private ProductStockAdjustRequest adjustRequest() {
        ProductStockAdjustRequest request = new ProductStockAdjustRequest();
        request.setMode(StockAdjustMode.SET);
        request.setQuantity(0);
        request.setReason("售罄");
        request.setRequestId("req-1");
        return request;
    }
}
