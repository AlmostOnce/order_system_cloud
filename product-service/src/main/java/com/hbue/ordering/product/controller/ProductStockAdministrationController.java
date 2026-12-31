package com.hbue.ordering.product.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.Audited;
import com.hbue.ordering.product.dto.request.ProductStockAdjustRequest;
import com.hbue.ordering.product.service.ProductStockAdminService;
import com.hbue.ordering.product.vo.ProductAdminStockVO;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理端菜品库存接口。
 *
 * <p>权限按操作区分：库存读取对店主与食堂经理开放（只读），库存调整仅允许店主；
 * 具体档口范围与菜品归属由 Service 再次按 JWT 用户校验。库存为 0 只表示售罄，
 * 不改变菜品上下架状态。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Validated
@RestController
@Tag(name = "商品管理接口")
@RequestMapping("/products/admin")
public class ProductStockAdministrationController {

    /**
     * 管理端库存服务。
     */
    private final ProductStockAdminService productStockAdminService;

    /**
     * 创建管理端库存 Controller。
     *
     * @param productStockAdminService 管理端库存服务
     */
    public ProductStockAdministrationController(ProductStockAdminService productStockAdminService) {
        this.productStockAdminService = productStockAdminService;
    }

    /**
     * 查询操作者范围内的档口全部菜品库存。
     *
     * @param jwt      当前登录操作者 JWT
     * @param windowId 档口 ID
     * @return 菜品库存列表
     */
    @GetMapping("/windows/{windowId}/stocks")
    @PreAuthorize("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER')")
    public ApiResponse<List<ProductAdminStockVO>> listWindowStocks(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("windowId") @Positive Long windowId
    ) {
        return ApiResponse.success(
                productStockAdminService.listWindowStocks(operatorId(jwt), windowId)
        );
    }

    /**
     * 调整指定档口菜品的库存，仅店主可操作并写入审计。
     *
     * @param jwt       当前登录操作者 JWT
     * @param windowId  档口 ID
     * @param productId 菜品 ID
     * @param request   调整方式、数量、原因与幂等键
     * @return 调整后的库存视图
     */
    @PutMapping("/windows/{windowId}/products/{productId}/stock")
    @PreAuthorize("hasRole('STALL_MANAGER')")
    @Audited(action = "STOCK_ADJUST", targetType = "PRODUCT", targetId = "#productId")
    public ApiResponse<ProductAdminStockVO> adjustStock(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("windowId") @Positive Long windowId,
            @PathVariable("productId") @Positive Long productId,
            @Valid @RequestBody ProductStockAdjustRequest request
    ) {
        return ApiResponse.success(
                productStockAdminService.adjustStock(operatorId(jwt), windowId, productId, request)
        );
    }

    /**
     * 从 JWT subject 提取操作者用户 ID。
     *
     * @param jwt 当前登录 JWT
     * @return 用户 ID
     */
    private Long operatorId(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());
    }
}
