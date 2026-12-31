package com.hbue.ordering.product.controller;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import com.hbue.ordering.product.api.vo.RestaurantInfoVO;
import com.hbue.ordering.product.api.vo.WindowInfoVO;
import com.hbue.ordering.product.mapper.DiningWindowMapper;
import com.hbue.ordering.product.mapper.ProductMapper;
import com.hbue.ordering.product.mapper.RestaurantMapper;
import com.hbue.ordering.product.model.DiningWindowDO;
import com.hbue.ordering.product.model.ProductDO;
import com.hbue.ordering.product.model.RestaurantDO;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 档口与餐厅内部查询接口。
 *
 * <p>供 order-service、user-service 完成数据范围校验时使用：
 * 把档口换算为所属餐厅、确认餐厅真实存在。
 * 本接口不在 Gateway 路由内，外部无法访问，调用方需携带共享密钥。</p>
 *
 * @author order-system
 * @date 2026-10-13
 */
@RestController
@Tag(name = "内部接口（服务间调用）")
@RequestMapping("/internal")
public class InternalCatalogController {

    /**
     * 窗口数据 Mapper。
     */
    private final DiningWindowMapper diningWindowMapper;
    private final com.hbue.ordering.product.service.WindowCatalogService windowCatalog;

    /**
     * 餐厅数据 Mapper。
     */
    private final RestaurantMapper restaurantMapper;

    /**
     * 菜品数据 Mapper，用于批量补全菜品名称。
     */
    private final ProductMapper productMapper;

    /**
     * 内部调用共享密钥校验器。
     */
    private final InternalScopeTokenVerifier internalScopeTokenVerifier;

    /**
     * 创建档口与餐厅内部查询接口。
     *
     * @param diningWindowMapper         窗口数据 Mapper
     * @param restaurantMapper           餐厅数据 Mapper
     * @param productMapper              菜品数据 Mapper
     * @param internalScopeTokenVerifier 内部调用共享密钥校验器
     */
    public InternalCatalogController(
            DiningWindowMapper diningWindowMapper,
            RestaurantMapper restaurantMapper,
            ProductMapper productMapper,
            InternalScopeTokenVerifier internalScopeTokenVerifier,
            com.hbue.ordering.product.service.WindowCatalogService windowCatalog
    ) {
        this.diningWindowMapper = diningWindowMapper;
        this.windowCatalog = windowCatalog;
        this.restaurantMapper = restaurantMapper;
        this.productMapper = productMapper;
        this.internalScopeTokenVerifier = internalScopeTokenVerifier;
    }

    /**
     * 批量读取订单展示所需的店铺名称；校验内部凭据后交给目录服务。
     */
    @GetMapping("/windows/names")
    public ApiResponse<java.util.Map<Long, String>> windowNames(
            @org.springframework.web.bind.annotation.RequestParam("windowIds") java.util.List<Long> ids,
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        internalScopeTokenVerifier.verify(token);
        return ApiResponse.success(windowCatalog.names(ids));
    }

    /**
     * 按餐厅批量查询其全部档口 ID。
     *
     * <p>供 user-service 把餐厅经理持有的餐厅范围展开为档口集合，用于收敛
     * “数据范围候选账号”的检索口径。该接口只返回档口主键，不返回名称、图片或
     * 菜单等业务数据；调用方仍需自行校验其是否有权访问对应餐厅。餐厅集合为空时
     * 直接返回空列表，不执行 SQL，避免生成 `IN ()` 语法错误。</p>
     *
     * @param restaurantIds 餐厅 ID 集合
     * @param token         服务间共享密钥
     * @return 这些餐厅下的档口 ID 列表
     */
    @GetMapping("/windows/ids")
    public ApiResponse<java.util.List<Long>> windowIdsByRestaurants(
            @org.springframework.web.bind.annotation.RequestParam("restaurantIds")
            java.util.List<Long> restaurantIds,
            @RequestHeader(value = "X-Internal-Token", required = false) String token
    ) {
        // 内部调用必须携带正确的共享密钥，失败时统一返回 401。
        internalScopeTokenVerifier.verify(token);
        if (restaurantIds == null || restaurantIds.isEmpty()) {
            return ApiResponse.success(java.util.List.of());
        }
        return ApiResponse.success(
                diningWindowMapper.selectIdsByRestaurantIds(restaurantIds)
        );
    }

    /**
     * 批量读取菜品名称。
     *
     * <p>管理端菜品评价列表只保存菜品编号，展示名称时由评论服务调用本接口补全。
     * 只返回编号到名称的只读映射，不包含价格、库存、规格等经营字段；上下架状态不影响
     * 历史评价展示。参数限制与餐厅名称接口一致：1–100 个正数主键，缺失的菜品不返回，
     * 由调用方回退展示编号。</p>
     *
     * @param productIds 菜品 ID 集合
     * @param token      服务间共享密钥
     * @return 菜品 ID 到名称的映射
     */
    @GetMapping("/products/names")
    public ApiResponse<Map<Long, String>> productNames(
            @RequestParam("productIds") java.util.List<Long> productIds,
            @RequestHeader(value = "X-Internal-Token", required = false) String token
    ) {
        // 内部调用必须携带正确的共享密钥，失败时统一返回 401。
        internalScopeTokenVerifier.verify(token);
        if (productIds == null || productIds.isEmpty() || productIds.size() > 100
                || productIds.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "菜品查询参数不正确");
        }
        Map<Long, String> names = new LinkedHashMap<>();
        for (ProductDO product : productMapper.selectNamesByIds(productIds.stream().distinct().toList())) {
            if (product.getProductId() != null && product.getProductName() != null) {
                names.put(product.getProductId(), product.getProductName());
            }
        }
        return ApiResponse.success(names);
    }

    /**
     * 批量读取档口与所属餐厅的映射。
     *
     * <p>统计服务需要把窗口级流水归组到食堂，但管理端角色不一定拥有档口管理接口权限，
     * 因此由内部契约提供只读映射。不传 {@code windowIds} 时返回全部档口，供全平台统计使用。</p>
     *
     * @param windowIds 档口 ID 集合；为空表示全部档口
     * @param token     服务间共享密钥
     * @return 档口 ID 到餐厅 ID 的映射
     */
    @GetMapping("/windows/restaurant-map")
    public ApiResponse<Map<Long, Long>> windowRestaurantMap(
            @RequestParam(value = "windowIds", required = false) java.util.List<Long> windowIds,
            @RequestHeader(value = "X-Internal-Token", required = false) String token
    ) {
        internalScopeTokenVerifier.verify(token);
        Map<Long, Long> mapping = new LinkedHashMap<>();
        for (DiningWindowDO window : diningWindowMapper.selectWindowRestaurantPairs(windowIds)) {
            if (window.getWindowId() != null && window.getRestaurantId() != null) {
                mapping.put(window.getWindowId(), window.getRestaurantId());
            }
        }
        return ApiResponse.success(mapping);
    }

    /**
     * 查询档口基本信息。
     *
     * @param windowId      档口 ID
     * @param internalToken 服务间共享密钥
     * @return 档口信息；档口不存在时 data 为 null
     */
    @GetMapping("/windows/{windowId}")
    public ApiResponse<WindowInfoVO> getWindow(
            @PathVariable("windowId") Long windowId,
            @RequestHeader(value = "X-Internal-Token", required = false)
            String internalToken
    ) {
        // 内部调用必须携带正确的共享密钥，失败时统一返回 401。
        internalScopeTokenVerifier.verify(internalToken);

        DiningWindowDO window = diningWindowMapper.selectById(windowId);
        if (window == null) {
            return ApiResponse.success(null);
        }
        return ApiResponse.success(WindowInfoVO.builder()
                .windowId(window.getWindowId())
                .windowName(window.getWindowName())
                .restaurantId(window.getRestaurantId())
                .status(window.getStatus())
                .build());
    }

    /**
     * 批量读取餐厅名称。
     *
     * <p>经营统计服务把档口流水归组到食堂后需要展示食堂名称，但管理端角色不一定拥有餐厅
     * 管理接口权限，因此由内部契约提供只读名称映射。只接受 1-100 个正数主键，避免无界
     * 查询与非法 SQL；已删除或缺失的餐厅不返回，由调用方按编号兜底展示。</p>
     *
     * @param restaurantIds 餐厅 ID 集合
     * @param token         服务间共享密钥
     * @return 餐厅 ID 到名称的映射
     */
    @GetMapping("/restaurants/names")
    public ApiResponse<Map<Long, String>> restaurantNames(
            @RequestParam("restaurantIds") java.util.List<Long> restaurantIds,
            @RequestHeader(value = "X-Internal-Token", required = false) String token
    ) {
        // 内部调用必须携带正确的共享密钥，失败时统一返回 401。
        internalScopeTokenVerifier.verify(token);
        if (restaurantIds == null || restaurantIds.isEmpty() || restaurantIds.size() > 100
                || restaurantIds.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "食堂查询参数不正确");
        }
        Map<Long, String> names = new LinkedHashMap<>();
        for (RestaurantDO restaurant : restaurantMapper.selectNamesByIds(
                restaurantIds.stream().distinct().toList())) {
            if (restaurant.getRestaurantId() != null && restaurant.getRestaurantName() != null) {
                names.put(restaurant.getRestaurantId(), restaurant.getRestaurantName());
            }
        }
        return ApiResponse.success(names);
    }

    /**
     * 查询餐厅基本信息。
     *
     * @param restaurantId  餐厅 ID
     * @param internalToken 服务间共享密钥
     * @return 餐厅信息；餐厅不存在时 data 为 null
     */
    @GetMapping("/restaurants/{restaurantId}")
    public ApiResponse<RestaurantInfoVO> getRestaurant(
            @PathVariable("restaurantId") Long restaurantId,
            @RequestHeader(value = "X-Internal-Token", required = false)
            String internalToken
    ) {
        // 内部调用必须携带正确的共享密钥，失败时统一返回 401。
        internalScopeTokenVerifier.verify(internalToken);

        RestaurantDO restaurant = restaurantMapper.selectById(restaurantId);
        if (restaurant == null) {
            return ApiResponse.success(null);
        }
        return ApiResponse.success(RestaurantInfoVO.builder()
                .restaurantId(restaurant.getRestaurantId())
                .restaurantCode(restaurant.getRestaurantCode())
                .restaurantName(restaurant.getRestaurantName())
                .status(restaurant.getStatus())
                .build());
    }
}
