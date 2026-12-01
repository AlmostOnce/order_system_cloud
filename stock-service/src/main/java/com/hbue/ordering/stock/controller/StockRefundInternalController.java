package com.hbue.ordering.stock.controller;

import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import com.hbue.ordering.stock.api.dto.StockRefundRequest;
import com.hbue.ordering.stock.service.StockRefundService;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

/**
 * 库存部分退款内部接口，不能经由学生端指定数量直接补库存。
 *
 * <p>只供订单服务在部分退款时按实际退款明细回补库存，调用方必须携带共享密钥
 * {@code X-Internal-Token}，且不配置网关路由，外部无法直接访问。</p>
 *
 * <p>业务失败（如回补数量超过原订单剩余扣减数量）在本控制器内转换为携带业务错误码的
 * 失败响应并保持 HTTP 200，与 {@link StockInternalController} 的处理保持一致。
 * 若按 4xx 返回，Feign 会抛异常并被调用方的降级逻辑接管，把「回补超过原订单剩余扣减数量」
 * 这类店主可自行修正的原因替换成笼统的「服务不可用」或「系统内部异常」。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@RestController
@Tag(name = "内部接口（服务间调用）")
@RequestMapping("/internal/stocks")
public class StockRefundInternalController {

    /**
     * 库存退款回补业务服务。
     */
    private final StockRefundService refunds;

    /**
     * 内部调用共享密钥校验器。
     */
    private final InternalScopeTokenVerifier tokens;

    /**
     * 创建库存退款内部接口。
     *
     * @param refunds 退款回补业务服务
     * @param tokens  内部调用共享密钥校验器
     */
    public StockRefundInternalController(StockRefundService refunds, InternalScopeTokenVerifier tokens) {
        this.refunds = refunds;
        this.tokens = tokens;
    }

    /**
     * 按退款明细回补库存。
     *
     * @param token   服务间共享密钥；缺失或错误时由校验器抛出未授权异常
     * @param command 回补请求，包含订单号、档口与菜品明细
     * @return 统一成功响应，data 为重补后的说明；业务失败时返回携带原始错误码的失败响应
     */
    @PostMapping("/refund")
    public ApiResponse<String> restore(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @Valid @RequestBody StockRefundRequest command
    ) {
        // 内部调用必须先校验共享密钥，失败时保持 401 语义，不进入业务逻辑。
        tokens.verify(token);

        try {
            return ApiResponse.success(refunds.restore(command));
        } catch (BusinessException exception) {
            // 业务失败按统一响应体返回（HTTP 200），保留「回补超过原订单剩余扣减数量」等具体原因。
            return businessFailure(exception);
        }
    }

    /**
     * 把业务异常转换为带错误码的失败响应。
     *
     * @param exception 业务异常
     * @return 携带原始错误码与提示的失败响应，data 为 null
     */
    private ApiResponse<String> businessFailure(BusinessException exception) {
        // 原样保留服务层抛出的错误码与提示，调用方据此区分业务拒绝与真正的服务故障。
        return ApiResponse.failure(exception.getErrorCode(), exception.getMessage());
    }
}
