package com.hbue.ordering.product.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.Audited;
import com.hbue.ordering.product.dto.request.ProductCategorySaveRequest;
import com.hbue.ordering.product.dto.request.ProductSaveRequest;
import com.hbue.ordering.product.dto.request.WindowSaveRequest;
import com.hbue.ordering.product.service.ProductAdministrationService;
import com.hbue.ordering.product.vo.ProductAdminVO;
import com.hbue.ordering.product.vo.ProductCategoryAdminVO;
import com.hbue.ordering.product.vo.WindowAdminVO;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 窗口、分类和菜品管理接口。
 *
 * <p>角色门禁按操作区分：档口负责人可维护档口与菜单的全部字段；餐厅经理可维护档口资料、
 * 启停与营业状态，菜单只读，且仅保留单品紧急下架权。技术角色 {@code SYSTEM_ADMIN}
 * 不参与业务数据管理。每个接口还会把当前操作者传给 Service，
 * 由 Service 完成数据范围校验（档口、菜单属公开资源，越权返回 403）。</p>
 *
 * @author order-system
 * @date 2026-09-28
 */
@Validated
@RestController
@Tag(name = "商品管理接口")
@RequestMapping("/products/admin")
public class ProductAdministrationController {

    /**
     * 目录管理服务。
     */
    private final ProductAdministrationService productAdministrationService;

    /**
     * 创建目录管理 Controller。
     *
     * @param productAdministrationService 目录管理服务
     */
    public ProductAdministrationController(
            ProductAdministrationService productAdministrationService
    ) {
        this.productAdministrationService = productAdministrationService;
    }

    /**
     * 查询操作者范围内的窗口，包括已停用窗口。
     *
     * @param jwt 当前登录操作者 JWT
     * @return 窗口列表
     */
    @GetMapping("/windows")
    @PreAuthorize("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER')")
    public ApiResponse<List<WindowAdminVO>> listWindows(
            @AuthenticationPrincipal Jwt jwt
    ) {
        return ApiResponse.success(
                productAdministrationService.listWindows(operatorId(jwt))
        );
    }

    /**
     * 在操作者范围内的餐厅创建窗口。
     *
     * @param jwt     当前登录操作者 JWT
     * @param request 窗口字段
     * @return 新建窗口
     */
    @PostMapping("/windows")
    @PreAuthorize("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER')")
    @Audited(action = "WINDOW_CREATE", targetType = "WINDOW")
    public ApiResponse<WindowAdminVO> createWindow(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody WindowSaveRequest request
    ) {
        return ApiResponse.success(
                productAdministrationService.createWindow(
                        operatorId(jwt),
                        request
                )
        );
    }

    /**
     * 全量更新窗口。
     *
     * @param jwt      当前登录操作者 JWT
     * @param windowId 窗口 ID
     * @param request  窗口字段
     * @return 更新后的窗口
     */
    @PutMapping("/windows/{windowId}")
    @PreAuthorize("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER')")
    @Audited(action = "WINDOW_UPDATE", targetType = "WINDOW", targetId = "#windowId")
    public ApiResponse<WindowAdminVO> updateWindow(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("windowId") @Positive Long windowId,
            @Valid @RequestBody WindowSaveRequest request
    ) {
        return ApiResponse.success(
                productAdministrationService.updateWindow(
                        operatorId(jwt),
                        windowId,
                        request
                )
        );
    }

    /**
     * 停用窗口。
     *
     * @param jwt      当前登录操作者 JWT
     * @param windowId 窗口 ID
     * @return 空成功响应
     */
    @DeleteMapping("/windows/{windowId}")
    @PreAuthorize("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER')")
    @Audited(action = "WINDOW_DISABLE", targetType = "WINDOW", targetId = "#windowId")
    public ApiResponse<Void> disableWindow(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("windowId") @Positive Long windowId
    ) {
        productAdministrationService.disableWindow(operatorId(jwt), windowId);
        return ApiResponse.success(null);
    }

    /**
     * 查询窗口下所有分类，包括已停用分类。
     *
     * @param jwt      当前登录操作者 JWT
     * @param windowId 窗口 ID
     * @return 分类列表
     */
    @GetMapping("/windows/{windowId}/categories")
    @PreAuthorize("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER')")
    public ApiResponse<List<ProductCategoryAdminVO>> listCategories(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("windowId") @Positive Long windowId
    ) {
        return ApiResponse.success(
                productAdministrationService.listCategories(
                        operatorId(jwt),
                        windowId
                )
        );
    }

    /**
     * 在窗口下创建分类。
     *
     * @param jwt      当前登录操作者 JWT
     * @param windowId 窗口 ID
     * @param request  分类字段
     * @return 新建分类
     */
    @PostMapping("/windows/{windowId}/categories")
    @PreAuthorize("hasRole('STALL_MANAGER')")
    @Audited(action = "CATEGORY_CREATE", targetType = "CATEGORY")
    public ApiResponse<ProductCategoryAdminVO> createCategory(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("windowId") @Positive Long windowId,
            @Valid @RequestBody ProductCategorySaveRequest request
    ) {
        return ApiResponse.success(
                productAdministrationService.createCategory(
                        operatorId(jwt),
                        windowId,
                        request
                )
        );
    }

    /**
     * 全量更新分类。
     *
     * @param jwt        当前登录操作者 JWT
     * @param categoryId 分类 ID
     * @param request    分类字段
     * @return 更新后的分类
     */
    @PutMapping("/categories/{categoryId}")
    @PreAuthorize("hasRole('STALL_MANAGER')")
    @Audited(action = "CATEGORY_UPDATE", targetType = "CATEGORY", targetId = "#categoryId")
    public ApiResponse<ProductCategoryAdminVO> updateCategory(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("categoryId") @Positive Long categoryId,
            @Valid @RequestBody ProductCategorySaveRequest request
    ) {
        return ApiResponse.success(
                productAdministrationService.updateCategory(
                        operatorId(jwt),
                        categoryId,
                        request
                )
        );
    }

    /**
     * 停用分类。
     *
     * @param jwt        当前登录操作者 JWT
     * @param categoryId 分类 ID
     * @return 空成功响应
     */
    @DeleteMapping("/categories/{categoryId}")
    @PreAuthorize("hasRole('STALL_MANAGER')")
    @Audited(action = "CATEGORY_DISABLE", targetType = "CATEGORY", targetId = "#categoryId")
    public ApiResponse<Void> disableCategory(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("categoryId") @Positive Long categoryId
    ) {
        productAdministrationService.disableCategory(
                operatorId(jwt),
                categoryId
        );
        return ApiResponse.success(null);
    }

    /**
     * 查询窗口下所有菜品，包括已下架菜品。
     *
     * @param jwt      当前登录操作者 JWT
     * @param windowId 窗口 ID
     * @return 菜品列表
     */
    @GetMapping("/windows/{windowId}/products")
    @PreAuthorize("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER')")
    public ApiResponse<List<ProductAdminVO>> listProducts(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("windowId") @Positive Long windowId
    ) {
        return ApiResponse.success(
                productAdministrationService.listProducts(
                        operatorId(jwt),
                        windowId
                )
        );
    }

    /**
     * 在窗口下创建菜品。
     *
     * @param jwt      当前登录操作者 JWT
     * @param windowId 窗口 ID
     * @param request  菜品字段
     * @return 新建菜品
     */
    @PostMapping("/windows/{windowId}/products")
    @PreAuthorize("hasRole('STALL_MANAGER')")
    @Audited(action = "PRODUCT_CREATE", targetType = "PRODUCT")
    public ApiResponse<ProductAdminVO> createProduct(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("windowId") @Positive Long windowId,
            @Valid @RequestBody ProductSaveRequest request
    ) {
        return ApiResponse.success(
                productAdministrationService.createProduct(
                        operatorId(jwt),
                        windowId,
                        request
                )
        );
    }

    /**
     * 查询菜品详情。
     *
     * @param jwt       当前登录操作者 JWT
     * @param productId 菜品 ID
     * @return 菜品详情
     */
    @GetMapping("/products/{productId}")
    @PreAuthorize("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER')")
    public ApiResponse<ProductAdminVO> getProduct(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("productId") @Positive Long productId
    ) {
        return ApiResponse.success(
                productAdministrationService.getProduct(
                        operatorId(jwt),
                        productId
                )
        );
    }

    /**
     * 全量更新菜品。
     *
     * @param jwt       当前登录操作者 JWT
     * @param productId 菜品 ID
     * @param request   菜品字段
     * @return 更新后的菜品
     */
    @PutMapping("/products/{productId}")
    @PreAuthorize("hasRole('STALL_MANAGER')")
    @Audited(action = "PRODUCT_UPDATE", targetType = "PRODUCT", targetId = "#productId")
    public ApiResponse<ProductAdminVO> updateProduct(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("productId") @Positive Long productId,
            @Valid @RequestBody ProductSaveRequest request
    ) {
        return ApiResponse.success(
                productAdministrationService.updateProduct(
                        operatorId(jwt),
                        productId,
                        request
                )
        );
    }

    /**
     * 下架菜品（软下架，不是物理删除）。
     *
     * <p>这是餐厅经理在菜单上唯一的写权限：发现违规或售罄菜品时可紧急下架。
     * 记录保留、历史订单不受影响，重复调用幂等；上架仍只能由店主走
     * {@code PUT /products/{productId}}，经理调用该接口会被 403 拒绝。</p>
     *
     * @param jwt       当前登录操作者 JWT
     * @param productId 菜品 ID
     * @return 空成功响应
     */
    @DeleteMapping("/products/{productId}")
    @PreAuthorize("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER')")
    @Audited(action = "PRODUCT_DISABLE", targetType = "PRODUCT", targetId = "#productId")
    public ApiResponse<Void> disableProduct(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("productId") @Positive Long productId
    ) {
        productAdministrationService.disableProduct(operatorId(jwt), productId);
        return ApiResponse.success(null);
    }

    /**
     * 从 JWT 中取出当前操作者 ID。
     *
     * @param jwt 当前登录操作者 JWT
     * @return 操作者用户 ID
     */
    private Long operatorId(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());
    }
}
