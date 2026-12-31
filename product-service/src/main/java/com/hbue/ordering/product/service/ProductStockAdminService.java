package com.hbue.ordering.product.service;

import com.hbue.ordering.product.dto.request.ProductStockAdjustRequest;
import com.hbue.ordering.product.vo.ProductAdminStockVO;

import java.util.List;

/**
 * 管理端库存查询与调整服务。
 *
 * <p>角色门禁由 Controller 的 {@code @PreAuthorize} 负责：只读允许店主与食堂经理，
 * 写操作仅允许店主；本服务仍按操作者校验窗口数据范围，并校验菜品确属目标窗口，
 * 防止跨窗口读取或调整。库存事实由 stock-service 维护，本服务只转发并校验结果完整性。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
public interface ProductStockAdminService {

    /**
     * 查询指定档口全部菜品的库存。
     *
     * @param operatorId 当前登录操作者 ID
     * @param windowId   档口 ID
     * @return 按菜品排序的库存列表；未配置库存的菜品 configured=false
     */
    List<ProductAdminStockVO> listWindowStocks(Long operatorId, Long windowId);

    /**
     * 调整指定档口菜品的库存。
     *
     * @param operatorId 当前登录操作者 ID
     * @param windowId   档口 ID
     * @param productId  菜品 ID，必须属于目标档口
     * @param request    调整方式、数量、原因与幂等键
     * @return 调整后的库存视图
     */
    ProductAdminStockVO adjustStock(
            Long operatorId,
            Long windowId,
            Long productId,
            ProductStockAdjustRequest request
    );
}
