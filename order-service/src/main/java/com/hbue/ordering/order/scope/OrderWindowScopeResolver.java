package com.hbue.ordering.order.scope;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.scope.DataScopeService;
import com.hbue.ordering.common.core.scope.UserScopeSnapshot;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.client.WindowInternalClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 把操作者数据范围解析为可统计的档口集合。
 *
 * <p>订单与退款队列的计数都按档口收敛，但范围快照只保存「直接授权的档口」
 * 与「餐厅范围」两类事实。餐厅经理持有的是餐厅范围，必须先经 product-service
 * 展开为该餐厅下的档口，才能与订单的 {@code window_id} 对齐。展开逻辑集中
 * 在本组件，订单计数与退款计数复用同一口径，避免两处各写一套导致数字不一致。</p>
 *
 * <p>远程展开失败时抛出服务不可用，不回退为空范围：空范围会让待办显示为 0，
 * 被误读成「没有待办」，比明确报错更危险。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Service
public class OrderWindowScopeResolver {

    /**
     * 订单数据范围判定服务，范围事实来自 user-service。
     */
    private final DataScopeService dataScopeService;

    /**
     * 档口与餐厅内部查询客户端，用于展开餐厅范围。
     */
    private final WindowInternalClient windowInternalClient;

    /**
     * 服务间共享密钥。
     */
    private final String internalScopeToken;

    /**
     * 创建档口范围解析组件。
     *
     * @param dataScopeService     数据范围判定服务
     * @param windowInternalClient 档口与餐厅内部查询客户端
     * @param internalScopeToken   服务间共享密钥
     */
    public OrderWindowScopeResolver(
            DataScopeService dataScopeService,
            WindowInternalClient windowInternalClient,
            @Value("${internal.scope.token:}") String internalScopeToken
    ) {
        this.dataScopeService = dataScopeService;
        this.windowInternalClient = windowInternalClient;
        this.internalScopeToken = internalScopeToken;
    }

    /**
     * 解析操作者可统计的档口集合。
     *
     * @param operatorId 操作者用户 ID
     * @return 范围结果；全平台范围时 {@code platform = true}，否则返回去重后的档口集合
     * @throws BusinessException 操作者无效或商品服务不可用时抛出
     */
    public WindowScope resolve(Long operatorId) {
        if (operatorId == null) {
            throw new BusinessException(
                    CommonErrorCode.UNAUTHORIZED,
                    "未登录或登录已过期"
            );
        }
        UserScopeSnapshot snapshot = dataScopeService.loadScopes(operatorId);
        if (snapshot.isPlatformScope()) {
            return new WindowScope(true, List.of());
        }

        Set<Long> windowIds = new LinkedHashSet<>(snapshot.getWindowIds());
        if (!snapshot.getRestaurantIds().isEmpty()) {
            windowIds.addAll(expandRestaurantWindows(
                    new ArrayList<>(snapshot.getRestaurantIds())
            ));
        }
        return new WindowScope(false, List.copyOf(windowIds));
    }

    /**
     * 通过 product-service 把餐厅集合展开为档口集合。
     *
     * <p>餐厅下暂时没有档口时返回空列表，不影响其他直接授权档口的统计；
     * 远程失败则整体失败，交由调用方返回 503。</p>
     *
     * @param restaurantIds 餐厅 ID 列表，保证非空
     * @return 档口 ID 列表
     */
    private List<Long> expandRestaurantWindows(List<Long> restaurantIds) {
        ApiResponse<List<Long>> response =
                windowInternalClient.getWindowIdsByRestaurants(
                        restaurantIds,
                        internalScopeToken
                );
        if (response == null
                || !CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
            throw new BusinessException(
                    CommonErrorCode.SERVICE_UNAVAILABLE,
                    "商品服务暂时不可用，无法统计授权档口"
            );
        }
        return response.getData() == null ? List.of() : response.getData();
    }

    /**
     * 解析结果。
     *
     * @param platform  是否全平台范围；为 true 时 {@code windowIds} 无意义
     * @param windowIds 去重后的档口集合；非全平台时可能为空
     */
    public record WindowScope(
            boolean platform,
            List<Long> windowIds
    ) {
    }
}
