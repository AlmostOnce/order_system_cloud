package com.hbue.ordering.payment.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.payment.service.PaymentAdminOperatorScope;
import com.hbue.ordering.payment.service.PaymentAdminQueryService;
import com.hbue.ordering.payment.vo.PaymentAdminRecordVO;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Positive;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理端支付单只读接口。
 *
 * <p>按 2026-12-30 决策 D4，可见角色为系统管理员与总经理：用于退款核对与掉单排障。
 * 本控制器只读，不提供关单、补偿重推或人工改状态；支付状态只能由渠道回调驱动。</p>
 *
 * <p>角色门禁只回答「这类操作你能不能做」，「这条订单你能不能看」由服务层按
 * 操作者的数据范围判定；前端隐藏入口不构成安全边界。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Validated
@RestController
@Tag(name = "支付管理接口")
@RequestMapping("/payments/admin")
public class PaymentAdministrationController {

    /**
     * 管理端支付只读查询服务。
     */
    private final PaymentAdminQueryService paymentAdminQueryService;

    /**
     * 创建管理端支付单只读控制器。
     *
     * @param paymentAdminQueryService 管理端支付只读查询服务
     */
    public PaymentAdministrationController(PaymentAdminQueryService paymentAdminQueryService) {
        this.paymentAdminQueryService = paymentAdminQueryService;
    }

    /**
     * 查询指定订单的全部支付单。
     *
     * <p>不写管理操作审计：读操作不是处置动作，写进审计只会污染操作流水。
     * 订单不存在或不在操作者范围内均返回 404，避免用错误码差异探测订单存在性。</p>
     *
     * @param jwt     当前登录操作者 JWT
     * @param orderId 订单 ID
     * @return 该订单的全部支付单
     */
    @GetMapping("/orders/{orderId}")
    @PreAuthorize("hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER')")
    public ApiResponse<List<PaymentAdminRecordVO>> listOrderPayments(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("orderId") @Positive Long orderId
    ) {
        return ApiResponse.success(
                paymentAdminQueryService.listOrderPayments(
                        PaymentAdminOperatorScope.of(
                                Long.valueOf(jwt.getSubject()),
                                jwt.getClaimAsStringList("roles")
                        ),
                        orderId
                )
        );
    }
}
