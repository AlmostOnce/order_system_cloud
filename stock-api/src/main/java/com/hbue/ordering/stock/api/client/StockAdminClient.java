package com.hbue.ordering.stock.api.client;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.stock.api.client.fallback.StockAdminClientFallbackFactory;
import com.hbue.ordering.stock.api.dto.StockAdminAdjustRequest;
import com.hbue.ordering.stock.api.vo.StockVO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/**
 * 管理端库存调整内部客户端。
 *
 * <p>仅供 product-service 在完成管理端角色与窗口范围校验后调用；使用共享密钥
 * {@code X-Internal-Token} 鉴权，不携带用户 JWT。该路径不在 Gateway 路由中，
 * 外部不能直接访问。既有 {@link StockServiceClient} 的契约保持不变，避免影响下单与菜单链路。</p>
 *
 * <p>降级工厂统一返回服务不可用，调用方必须把非成功业务码当作失败处理，
 * 绝不能把调整失败当成成功继续向前端反馈。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@FeignClient(
        name = "stock-service",
        contextId = "stockAdminClient",
        fallbackFactory = StockAdminClientFallbackFactory.class
)
public interface StockAdminClient {

    /**
     * 调整指定档口菜品的库存。
     *
     * @param windowId      档口 ID
     * @param productId     菜品 ID
     * @param internalToken 服务间共享密钥，缺失或错误时被库存服务拒绝
     * @param request       调整方式、数量、原因、幂等键与操作者
     * @return 调整后的库存视图；业务失败返回带原始错误码的失败响应
     */
    @PutMapping("/internal/stocks/admin/windows/{windowId}/products/{productId}")
    ApiResponse<StockVO> adjustStock(
            @PathVariable("windowId") Long windowId,
            @PathVariable("productId") Long productId,
            @RequestHeader("X-Internal-Token") String internalToken,
            @RequestBody StockAdminAdjustRequest request
    );
}
