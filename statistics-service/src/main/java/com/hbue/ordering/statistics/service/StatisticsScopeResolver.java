package com.hbue.ordering.statistics.service;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.client.WindowInternalClient;
import com.hbue.ordering.user.api.client.UserScopeInternalClient;
import com.hbue.ordering.user.api.vo.UserScopeVO;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 管理端报表的档口范围解析器。
 *
 * <p>统计服务不拥有授权数据，范围事实只来自 user-service：平台范围返回 null 表示不限档口；
 * 档口范围直接使用；餐厅范围通过 product-service 展开为下属档口。本类不做本地缓存，
 * 每次请求都读取最新范围，避免管理员调整范围后报表继续展示越权数据。</p>
 *
 * <p>失败策略为 fail closed：范围或餐厅档口无法确认时抛出 503，绝不把查询失败解释成
 * 空范围或全平台范围。范围内确实没有档口时返回空列表，由报表服务输出全零结果。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@Component
public class StatisticsScopeResolver {

    /**
     * 用户服务的数据范围内部客户端。
     */
    private final UserScopeInternalClient userScopes;

    /**
     * 商品服务的餐厅与档口内部客户端。
     */
    private final WindowInternalClient windows;

    /**
     * 服务间共享内部令牌，调用内部接口时通过请求头传递。
     */
    private final String internalToken;

    /**
     * 注入范围查询客户端与内部令牌。
     *
     * @param userScopes    用户范围内部客户端
     * @param windows       商品服务档口内部客户端
     * @param internalToken 服务间共享内部令牌
     */
    public StatisticsScopeResolver(UserScopeInternalClient userScopes,
                                   WindowInternalClient windows,
                                   @Value("${internal.scope.token}") String internalToken) {
        this.userScopes = userScopes;
        this.windows = windows;
        this.internalToken = internalToken;
    }

    /**
     * 解析操作者可统计的档口集合。
     *
     * @param operatorId 当前登录操作者 ID
     * @return null 表示全平台不限档口；空列表表示没有任何可统计档口
     * @throws BusinessException 用户或商品服务不可用、响应缺失时抛出 503
     */
    public List<Long> resolveWindowIds(Long operatorId) {
        if (operatorId == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "缺少报表操作者身份");
        }
        ApiResponse<UserScopeVO> response;
        try {
            response = userScopes.getScopes(operatorId, internalToken);
        } catch (RuntimeException exception) {
            // Feign 超时、连接失败或降级异常一律视为范围未知，必须拒绝本次统计。
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "用户服务暂时不可用，无法确认报表数据范围");
        }
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode()) || response.getData() == null) {
            // 范围未知时不能继续聚合，否则可能把全平台数据泄露给受限账号。
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "用户服务暂时不可用，无法确认报表数据范围");
        }
        UserScopeVO scope = response.getData();
        if (scope.isPlatform()) {
            return null;
        }
        Set<Long> windowIds = new LinkedHashSet<>();
        if (scope.getWindowIds() != null) {
            for (Long windowId : scope.getWindowIds()) {
                if (windowId != null && windowId > 0) windowIds.add(windowId);
            }
        }
        if (scope.getRestaurantIds() != null && !scope.getRestaurantIds().isEmpty()) {
            windowIds.addAll(expandRestaurantWindows(scope.getRestaurantIds()));
        }
        return new ArrayList<>(windowIds);
    }

    /**
     * 把餐厅范围展开为下属档口集合。
     *
     * @param restaurantIds 餐厅 ID 集合，调用方保证非空
     * @return 档口 ID 列表；餐厅暂时没有档口时返回空列表
     * @throws BusinessException 商品服务不可用时抛出 503，避免统计到范围外数据
     */
    private List<Long> expandRestaurantWindows(List<Long> restaurantIds) {
        ApiResponse<List<Long>> response;
        try {
            response = windows.getWindowIdsByRestaurants(restaurantIds, internalToken);
        } catch (RuntimeException exception) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "商品服务暂时不可用，无法确认餐厅档口范围");
        }
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "商品服务暂时不可用，无法确认餐厅档口范围");
        }
        return response.getData() == null ? List.of() : response.getData();
    }
}
