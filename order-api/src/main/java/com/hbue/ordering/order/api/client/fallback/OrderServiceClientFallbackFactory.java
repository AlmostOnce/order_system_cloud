package com.hbue.ordering.order.api.client.fallback;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessExceptions;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.order.api.client.OrderServiceClient;
import com.hbue.ordering.order.api.vo.OrderCartSnapshotVO;
import com.hbue.ordering.order.api.vo.OrderReorderSnapshotVO;
import feign.FeignException;
import org.springframework.cloud.openfeign.FallbackFactory;

/**
 * 订单读取降级：明确区分身份错误、不存在与暂时不可用，绝不伪造订单成功。
 * 不记录原始 HTTP 异常，避免异常内容携带用户订单详情或凭据。
 */
public class OrderServiceClientFallbackFactory implements FallbackFactory<OrderServiceClient> {
    /**
     * 根据本次调用失败创建安全的只读降级响应。
     *
     * @param cause 网络、HTTP 或 Sentinel 阻断异常
     * @return 每次读取均返回明确失败状态的客户端
     */
    @Override
    public OrderServiceClient create(Throwable cause) {
        // 4xx 业务拒绝已被 RemoteErrorDecoder 还原成业务异常，原样抛回；
        // 走到下面的只剩真正的传输故障与 5xx，此时才按状态码降级。
        BusinessExceptions.rethrowIfBusiness(cause);

        CommonErrorCode code = CommonErrorCode.SERVICE_UNAVAILABLE;
        if (cause instanceof FeignException exception) {
            // 保留安全边界的 HTTP 语义，其余异常统一要求调用方稍后重试清理。
            code = switch (exception.status()) {
                case 401 -> CommonErrorCode.UNAUTHORIZED;
                case 403 -> CommonErrorCode.FORBIDDEN;
                case 404 -> CommonErrorCode.NOT_FOUND;
                default -> CommonErrorCode.SERVICE_UNAVAILABLE;
            };
        }
        CommonErrorCode failureCode = code;
        return new OrderServiceClient() {
            /** 依赖失败时只返回错误，不提供可供删除购物车的订单证明。 */
            @Override
            public ApiResponse<OrderCartSnapshotVO> getOrder(Long orderId) {
                return ApiResponse.failure(failureCode);
            }

            /**
             * 依赖失败时同样只返回错误。
             *
             * <p>这里刻意不返回"空明细"的成功响应：再来一单若把空明细当成正常订单，
             * 会先清空本窗口购物车再写入零条，等于把学生的车清空且不告知。
             * 返回失败后由调用方提示稍后重试，购物车保持原样。</p>
             */
            @Override
            public ApiResponse<OrderReorderSnapshotVO> getOrderForReorder(Long orderId) {
                return ApiResponse.failure(failureCode);
            }

            /**
             * 内部回灌读取失败时同样只返回错误：购物车服务会把失败记录为跳过，
             * 关单结果不受影响，下一轮重试仍可再次回灌。
             */
            @Override
            public ApiResponse<OrderReorderSnapshotVO> getCartSnapshotForRestore(Long orderId, String token) {
                return ApiResponse.failure(failureCode);
            }
        };
    }
}
