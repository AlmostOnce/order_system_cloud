package com.hbue.ordering.product.api.client.fallback;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessExceptions;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.client.ProductServiceClient;
import com.hbue.ordering.product.api.dto.ProductQuoteDiagnosticRequest;
import com.hbue.ordering.product.api.dto.ProductQuoteDiagnosticResponse;
import com.hbue.ordering.product.api.dto.ProductQuoteRequest;
import com.hbue.ordering.product.api.dto.ProductQuoteResponse;
import feign.FeignException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

/**
 * 商品核价远程调用失败时创建统一降级客户端。
 *
 * <p>该工厂保留原始失败原因供日志排查，并向调用方返回服务不可用响应；
 * 降级结果不伪造价格或可售状态，调用方必须停止依赖该次核价继续创建订单。</p>
 *
 * @author order-system
 * @date 2026-09-28
 */
@Component
public class ProductServiceClientFallbackFactory
        implements FallbackFactory<ProductServiceClient> {

    /**
     * 降级日志记录器。
     */
    private static final Logger log = LoggerFactory.getLogger(
            ProductServiceClientFallbackFactory.class
    );

    /**
     * 根据本次远程调用的失败原因创建降级客户端。
     *
     * @param cause 远程调用失败原因
     * @return 调用核价方法时始终返回服务不可用响应的客户端
     */
    @Override
    public ProductServiceClient create(Throwable cause) {
        // 业务拒绝优先原样抛回，避免被下面的降级分支改写成「服务不可用」。
        BusinessExceptions.rethrowIfBusiness(cause);

        log.error("调用 product-service 核价接口失败", cause);
        if (cause instanceof FeignException feignException && feignException.status() == 400) {
            // 兜底分支：正常应由 RemoteErrorDecoder 把 400 转成业务异常并在此前抛出。
            // 保留它可在解码器未生效（如某服务自定义了 ErrorDecoder）时，
            // 仍把规格失效这类顾客可修正的问题表达为 400 而非 503。
            return new ProductServiceClient() {
                @Override
                public ApiResponse<ProductQuoteResponse> quote(ProductQuoteRequest request) {
                    return ApiResponse.failure(CommonErrorCode.BAD_REQUEST, "规格选择无效，请刷新菜单后重试");
                }

                /**
                 * 宽松核价失败时同样不能伪造"全部不可售"。
                 *
                 * <p>若在这里返回"每行都不可售"的成功响应，调用方会认为商品确实下架，
                 * 把顾客的菜静默剔除；返回服务不可用才能让调用方中止并保留原购物车。</p>
                 */
                @Override
                public ApiResponse<ProductQuoteDiagnosticResponse> diagnoseQuote(ProductQuoteDiagnosticRequest request) {
                    return ApiResponse.failure(CommonErrorCode.SERVICE_UNAVAILABLE, "商品服务暂时不可用");
                }

                @Override
                public ApiResponse<ProductQuoteDiagnosticResponse> diagnoseQuoteForRestore(
                        ProductQuoteDiagnosticRequest request, String token) {
                    return ApiResponse.failure(CommonErrorCode.SERVICE_UNAVAILABLE, "商品服务暂时不可用");
                }
            };
        }
        return new ProductServiceClient() {
            @Override
            public ApiResponse<ProductQuoteResponse> quote(ProductQuoteRequest request) {
                return ApiResponse.failure(CommonErrorCode.SERVICE_UNAVAILABLE, "商品服务暂时不可用");
            }

            @Override
            public ApiResponse<ProductQuoteDiagnosticResponse> diagnoseQuote(ProductQuoteDiagnosticRequest request) {
                return ApiResponse.failure(CommonErrorCode.SERVICE_UNAVAILABLE, "商品服务暂时不可用");
            }

            @Override
            public ApiResponse<ProductQuoteDiagnosticResponse> diagnoseQuoteForRestore(
                    ProductQuoteDiagnosticRequest request, String token) {
                return ApiResponse.failure(CommonErrorCode.SERVICE_UNAVAILABLE, "商品服务暂时不可用");
            }
        };
    }
}
