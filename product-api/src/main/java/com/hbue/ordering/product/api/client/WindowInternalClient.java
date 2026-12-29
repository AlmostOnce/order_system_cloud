package com.hbue.ordering.product.api.client;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.client.fallback.WindowInternalClientFallbackFactory;
import com.hbue.ordering.product.api.vo.RestaurantInfoVO;
import com.hbue.ordering.product.api.vo.WindowInfoVO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;

/**
 * 档口与餐厅内部查询客户端。
 *
 * <p>供业务服务完成数据范围校验时使用：
 * 把档口换算为所属餐厅、确认餐厅真实存在。
 * 属于服务间内部调用，使用共享密钥 {@code X-Internal-Token} 鉴权，
 * 该路径不在 Gateway 路由白名单内，外部无法直接访问。</p>
 *
 * @author order-system
 * @date 2026-10-13
 */
@FeignClient(
        name = "product-service",
        contextId = "windowInternalClient",
        fallbackFactory = WindowInternalClientFallbackFactory.class
)
public interface WindowInternalClient {
    /**
     * 批量读取当前店铺名称，包含停用店铺，供历史订单展示。
     */
    @GetMapping("/internal/windows/names")
    ApiResponse<java.util.Map<Long, String>> getWindowNames(
            @org.springframework.web.bind.annotation.RequestParam("windowIds") java.util.List<Long> windowIds,
            @RequestHeader("X-Internal-Token") String internalToken);

    /**
     * 批量读取餐厅名称。
     *
     * <p>经营统计按食堂归组流水后需要补全食堂名称；只返回主键到名称的映射，
     * 不包含联系方式、公告等管理字段。调用方需保证主键为正数且单批不超过 100 个。</p>
     *
     * @param restaurantIds 餐厅 ID 集合
     * @param internalToken 服务间共享密钥
     * @return 餐厅 ID 到名称的映射；远程不可用时返回服务不可用响应
     */
    @GetMapping("/internal/restaurants/names")
    ApiResponse<java.util.Map<Long, String>> getRestaurantNames(
            @org.springframework.web.bind.annotation.RequestParam("restaurantIds") java.util.List<Long> restaurantIds,
            @RequestHeader("X-Internal-Token") String internalToken);

    /**
     * 按餐厅批量查询档口 ID。
     *
     * <p>user-service 用于把餐厅经理的餐厅范围展开成档口集合，从而把候选账号
     * 收敛到本餐厅范围内。返回结果只含档口主键，不包含名称或菜单数据。</p>
     *
     * @param restaurantIds 餐厅 ID 集合，调用方保证非空
     * @param internalToken 服务间共享密钥
     * @return 档口 ID 列表；远程不可用时返回服务不可用响应
     */
    @GetMapping("/internal/windows/ids")
    ApiResponse<java.util.List<Long>> getWindowIdsByRestaurants(
            @org.springframework.web.bind.annotation.RequestParam("restaurantIds") java.util.List<Long> restaurantIds,
            @RequestHeader("X-Internal-Token") String internalToken);

    /**
     * 批量读取档口与所属餐厅的映射。
     *
     * <p>经营统计按食堂归组流水时使用；{@code windowIds} 为空表示读取全部档口。
     * 只返回主键映射，不包含名称、菜单或经营数据。</p>
     *
     * @param windowIds     档口 ID 集合；null 或空表示全部档口
     * @param internalToken 服务间共享密钥
     * @return 档口 ID 到餐厅 ID 的映射；远程不可用时返回服务不可用响应
     */
    @GetMapping("/internal/windows/restaurant-map")
    ApiResponse<java.util.Map<Long, Long>> getWindowRestaurantIds(
            @org.springframework.web.bind.annotation.RequestParam(value = "windowIds", required = false)
            java.util.List<Long> windowIds,
            @RequestHeader("X-Internal-Token") String internalToken);


    /**
     * 查询档口基本信息。
     *
     * @param windowId      档口 ID
     * @param internalToken 服务间共享密钥
     * @return 档口信息；档口不存在时 data 为 null
     */
    @GetMapping("/internal/windows/{windowId}")
    ApiResponse<WindowInfoVO> getWindow(
            @PathVariable("windowId") Long windowId,
            @RequestHeader("X-Internal-Token") String internalToken
    );

    /**
     * 查询餐厅基本信息。
     *
     * @param restaurantId  餐厅 ID
     * @param internalToken 服务间共享密钥
     * @return 餐厅信息；餐厅不存在时 data 为 null
     */
    @GetMapping("/internal/restaurants/{restaurantId}")
    ApiResponse<RestaurantInfoVO> getRestaurant(
            @PathVariable("restaurantId") Long restaurantId,
            @RequestHeader("X-Internal-Token") String internalToken
    );
}
