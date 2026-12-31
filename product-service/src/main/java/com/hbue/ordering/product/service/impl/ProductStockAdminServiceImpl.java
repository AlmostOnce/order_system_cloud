package com.hbue.ordering.product.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.error.ErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.scope.DataScopeService;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.dto.request.ProductStockAdjustRequest;
import com.hbue.ordering.product.mapper.DiningWindowMapper;
import com.hbue.ordering.product.mapper.ProductMapper;
import com.hbue.ordering.product.model.DiningWindowDO;
import com.hbue.ordering.product.model.ProductDO;
import com.hbue.ordering.product.service.ProductStockAdminService;
import com.hbue.ordering.product.vo.ProductAdminStockVO;
import com.hbue.ordering.stock.api.client.StockAdminClient;
import com.hbue.ordering.stock.api.client.StockServiceClient;
import com.hbue.ordering.stock.api.dto.StockAdminAdjustRequest;
import com.hbue.ordering.stock.api.error.StockErrorCode;
import com.hbue.ordering.stock.api.vo.StockVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理端库存查询与调整实现。
 *
 * <p>所有方法先校验操作者对该档口的范围权限，再访问商品库与库存服务；库存服务不可用或
 * 返回结构不合法时按服务不可用失败，绝不把查询失败当成零库存、把调整失败当成成功。
 * 窗口与菜品属于公开资源，越权统一返回 403，菜品不存在或不属于该窗口返回 404。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Service
public class ProductStockAdminServiceImpl implements ProductStockAdminService {

    /**
     * 日志记录器。
     */
    private static final Logger log = LoggerFactory.getLogger(ProductStockAdminServiceImpl.class);

    /**
     * 档口数据访问接口，用于校验档口存在与归属。
     */
    private final DiningWindowMapper diningWindowMapper;

    /**
     * 菜品数据访问接口，用于读取窗口菜品并校验菜品归属。
     */
    private final ProductMapper productMapper;

    /**
     * 数据范围判定服务。
     */
    private final DataScopeService dataScopeService;

    /**
     * 既有的库存读取内部客户端（只读批量查询，不修改其契约）。
     */
    private final StockServiceClient stockServiceClient;

    /**
     * 新增的管理端库存调整内部客户端。
     */
    private final StockAdminClient stockAdminClient;

    /**
     * 服务间共享密钥。
     */
    private final String internalToken;

    /**
     * 创建管理端库存服务。
     *
     * @param diningWindowMapper    档口数据访问接口
     * @param productMapper         菜品数据访问接口
     * @param dataScopeService      数据范围判定服务
     * @param stockServiceClient    库存读取内部客户端
     * @param stockAdminClient      库存调整内部客户端
     * @param internalToken         服务间共享密钥
     */
    public ProductStockAdminServiceImpl(
            DiningWindowMapper diningWindowMapper,
            ProductMapper productMapper,
            DataScopeService dataScopeService,
            StockServiceClient stockServiceClient,
            StockAdminClient stockAdminClient,
            @Value("${internal.scope.token:}") String internalToken
    ) {
        this.diningWindowMapper = diningWindowMapper;
        this.productMapper = productMapper;
        this.dataScopeService = dataScopeService;
        this.stockServiceClient = stockServiceClient;
        this.stockAdminClient = stockAdminClient;
        this.internalToken = internalToken;
    }

    /**
     * 查询档口全部菜品库存，按菜品排序展示。
     *
     * <p>先校验窗口范围与存在性，再一次性读取库存服务，避免逐菜品远程调用。
     * 库存服务返回的每条记录必须属于当前窗口且数值合法，否则整体按服务不可用拒绝，
     * 防止错配数据被展示成其他档口的库存。</p>
     */
    @Override
    public List<ProductAdminStockVO> listWindowStocks(Long operatorId, Long windowId) {
        validateId(windowId, "档口");
        dataScopeService.checkWindowAccess(operatorId, windowId);
        requireWindow(windowId);

        List<ProductDO> products = productMapper.selectList(
                new QueryWrapper<ProductDO>()
                        .eq("window_id", windowId)
                        .orderByAsc("sort_order")
                        .orderByAsc("product_id")
        );
        if (products.isEmpty()) {
            return List.of();
        }

        ApiResponse<List<StockVO>> response;
        try {
            response = stockServiceClient.getWindowStocks(windowId, internalToken);
        } catch (BusinessException exception) {
            // 远程业务拒绝原样上抛，保留其错误码与提示。
            throw exception;
        } catch (RuntimeException exception) {
            // 即使 Feign 降级未启用，也不能把查询失败误报为未配置/零库存。
            log.warn("管理端查询窗口库存失败：窗口 {}", windowId, exception);
            throw unavailable("库存暂时无法查询，请稍后重试");
        }
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                || response.getData() == null) {
            throw unavailable("库存暂时无法查询，请稍后重试");
        }

        // 严格校验返回行归属与数值，重复菜品同样视为数据异常，防止错配覆盖。
        Map<Long, StockVO> stockByProduct = new HashMap<>();
        for (StockVO stock : response.getData()) {
            if (stock == null || !windowId.equals(stock.getWindowId())
                    || stock.getProductId() == null || stock.getAvailableQty() == null
                    || stock.getAvailableQty() < 0 || stock.getTotalQty() == null
                    || stock.getTotalQty() < 0
                    || stockByProduct.putIfAbsent(stock.getProductId(), stock) != null) {
                throw unavailable("库存数据异常，请稍后重试");
            }
        }

        List<ProductAdminStockVO> result = new ArrayList<>(products.size());
        for (ProductDO product : products) {
            StockVO stock = stockByProduct.get(product.getProductId());
            result.add(toStockVO(product, stock));
        }
        return result;
    }

    /**
     * 调整指定档口菜品库存。
     *
     * <p>先校验窗口范围，再校验菜品存在且属于目标窗口，最后透传 JWT 操作者 ID 调用库存服务。
     * 远程业务失败保留库存服务原始提示（如调整后数量不能小于 0），网络异常统一转为服务不可用。</p>
     */
    @Override
    public ProductAdminStockVO adjustStock(
            Long operatorId,
            Long windowId,
            Long productId,
            ProductStockAdjustRequest request
    ) {
        validateId(windowId, "档口");
        validateId(productId, "菜品");
        if (request == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "库存调整参数不能为空");
        }
        dataScopeService.checkWindowAccess(operatorId, windowId);
        requireWindow(windowId);
        ProductDO product = requireProduct(productId);
        if (!windowId.equals(product.getWindowId())) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "菜品不存在");
        }

        StockAdminAdjustRequest remoteRequest = StockAdminAdjustRequest.builder()
                .mode(request.getMode())
                .quantity(request.getQuantity())
                .reason(request.getReason())
                .requestId(request.getRequestId())
                .operatorId(operatorId)
                .build();
        ApiResponse<StockVO> response;
        try {
            response = stockAdminClient.adjustStock(windowId, productId, internalToken, remoteRequest);
        } catch (BusinessException exception) {
            // 远程业务拒绝（如并发冲突）不能退化为笼统的服务不可用。
            throw exception;
        } catch (RuntimeException exception) {
            log.warn("管理端调整库存调用失败：窗口 {} 菜品 {}", windowId, productId, exception);
            throw unavailable("库存服务暂时不可用");
        }
        if (response == null) {
            throw unavailable("库存服务暂时不可用");
        }
        if (!CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
            throw remoteFailure(response.getCode(), response.getMessage());
        }
        StockVO stock = response.getData();
        if (stock == null || !windowId.equals(stock.getWindowId())
                || !productId.equals(stock.getProductId())
                || stock.getAvailableQty() == null || stock.getAvailableQty() < 0
                || stock.getTotalQty() == null || stock.getTotalQty() < 0) {
            throw unavailable("库存服务返回数据异常");
        }
        return toStockVO(product, stock);
    }

    /**
     * 把商品与库存快照组合为管理视图；未配置库存的菜品保留 null 库存字段。
     *
     * @param product 菜品记录
     * @param stock   库存快照；未配置时为 null
     * @return 管理端库存视图
     */
    private ProductAdminStockVO toStockVO(ProductDO product, StockVO stock) {
        return new ProductAdminStockVO(
                product.getProductId(),
                product.getWindowId(),
                product.getProductName(),
                product.getSaleStatus(),
                stock == null ? null : stock.getStockId(),
                stock == null ? null : stock.getTotalQty(),
                stock == null ? null : stock.getAvailableQty(),
                stock != null
        );
    }

    /**
     * 将库存服务业务失败码映射回本服务可抛出的业务异常。
     *
     * <p>库存服务通过 HTTP 200 + 业务码返回失败，以保留业务原因不被 Feign 降级覆盖；
     * 这里按码值还原 400/404/409，其余一律按服务不可用处理，避免把未知失败误判为成功。</p>
     *
     * @param code    业务错误码
     * @param message 错误提示
     * @return 业务异常
     */
    private BusinessException remoteFailure(String code, String message) {
        String text = message == null || message.isBlank() ? "库存服务暂时不可用" : message;
        ErrorCode errorCode = CommonErrorCode.SERVICE_UNAVAILABLE;
        if (CommonErrorCode.BAD_REQUEST.code().equals(code)) {
            errorCode = CommonErrorCode.BAD_REQUEST;
        } else if (CommonErrorCode.NOT_FOUND.code().equals(code)) {
            errorCode = CommonErrorCode.NOT_FOUND;
        } else if (CommonErrorCode.CONFLICT.code().equals(code)) {
            errorCode = CommonErrorCode.CONFLICT;
        } else if (CommonErrorCode.FORBIDDEN.code().equals(code)) {
            errorCode = CommonErrorCode.FORBIDDEN;
        } else if (StockErrorCode.STOCK_CONFLICT.code().equals(code)) {
            // 行锁竞争、乐观锁版本冲突等库存领域冲突统一映射为 409，便于前端提示刷新重试。
            errorCode = CommonErrorCode.CONFLICT;
        } else if (StockErrorCode.STOCK_NOT_FOUND.code().equals(code)) {
            errorCode = CommonErrorCode.NOT_FOUND;
        } else if (StockErrorCode.STOCK_NOT_ENOUGH.code().equals(code)) {
            errorCode = CommonErrorCode.CONFLICT;
        }
        return new BusinessException(errorCode, text);
    }

    /**
     * 构造库存服务不可用异常。
     *
     * @param message 提示文案
     * @return 业务异常
     */
    private BusinessException unavailable(String message) {
        return new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, message);
    }

    /**
     * 校验编号为正整数，避免非法 ID 进入范围查询或远程调用。
     *
     * @param id    编号
     * @param label 编号名称
     */
    private void validateId(Long id, String label) {
        if (id == null || id <= 0) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, label + " ID 必须为正整数");
        }
    }

    /**
     * 校验档口存在。
     *
     * @param windowId 档口 ID
     * @return 档口记录
     */
    private DiningWindowDO requireWindow(Long windowId) {
        DiningWindowDO window = diningWindowMapper.selectById(windowId);
        if (window == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "档口不存在");
        }
        return window;
    }

    /**
     * 校验菜品存在。
     *
     * @param productId 菜品 ID
     * @return 菜品记录
     */
    private ProductDO requireProduct(Long productId) {
        ProductDO product = productMapper.selectById(productId);
        if (product == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "菜品不存在");
        }
        return product;
    }
}
