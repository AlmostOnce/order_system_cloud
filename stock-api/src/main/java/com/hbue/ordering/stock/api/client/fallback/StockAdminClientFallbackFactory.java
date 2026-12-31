package com.hbue.ordering.stock.api.client.fallback;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessExceptions;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.stock.api.client.StockAdminClient;
import com.hbue.ordering.stock.api.dto.StockAdminAdjustRequest;
import com.hbue.ordering.stock.api.vo.StockVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

/**
 * 管理端库存调整内部客户端的降级工厂。
 *
 * <p>远程调用失败必须显式返回服务不可用，不能伪装成调整成功或返回默认库存；
 * 若失败原因是由远程业务拒绝还原的业务异常，则原样抛出，保留库存不足、并发冲突等具体原因。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Component
public class StockAdminClientFallbackFactory implements FallbackFactory<StockAdminClient> {

    /**
     * 降级日志记录器。
     */
    private static final Logger log = LoggerFactory.getLogger(StockAdminClientFallbackFactory.class);

    /**
     * 根据远程失败原因创建降级客户端。
     *
     * @param cause 远程调用失败原因
     * @return 所有方法都返回服务不可用响应的客户端
     */
    @Override
    public StockAdminClient create(Throwable cause) {
        // 业务拒绝由 RemoteErrorDecoder 还原成业务异常，必须原样抛回给调用方。
        BusinessExceptions.rethrowIfBusiness(cause);

        log.error("调用 stock-service 管理端库存调整接口失败", cause);
        return new StockAdminClient() {
            /**
             * 库存调整降级：返回服务不可用，调用方不得视为成功。
             */
            @Override
            public ApiResponse<StockVO> adjustStock(
                    Long windowId,
                    Long productId,
                    String internalToken,
                    StockAdminAdjustRequest request
            ) {
                return ApiResponse.failure(
                        CommonErrorCode.SERVICE_UNAVAILABLE,
                        "库存服务暂时不可用"
                );
            }
        };
    }
}
