package com.hbue.ordering.product.api.client;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.client.fallback.ProductServiceClientFallbackFactory;
import com.hbue.ordering.product.api.dto.ProductQuoteDiagnosticRequest;
import com.hbue.ordering.product.api.dto.ProductQuoteDiagnosticResponse;
import com.hbue.ordering.product.api.dto.ProductQuoteRequest;
import com.hbue.ordering.product.api.dto.ProductQuoteResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/**
 * 订单等后端服务调用商品服务的核价契约。
 *
 * <p>调用方提交窗口及逐行菜品、选项ID（兼容旧菜品ID列表），商品服务以自身数据库中的在售状态与当前价格为准，
 * 返回可参与订单金额计算的价格快照来源。本客户端只负责服务间 HTTP 契约，
 * 不承载订单价格计算，也不应由浏览器直接调用；远程调用失败由降级工厂转换为
 * 统一的服务不可用响应。</p>
 *
 * @author order-system
 * @date 2026-09-28
 */
@FeignClient(
        name = "product-service",
        fallbackFactory = ProductServiceClientFallbackFactory.class
)
public interface ProductServiceClient {

    /**
     * 批量核验窗口和菜品状态并取得商品服务当前价格。
     *
     * <p>返回集合只包含属于指定窗口、处于可售状态且分类有效的菜品；
     * 未出现在结果中的请求菜品由调用方视为不可下单；响应按菜品ID与选择键区分，
     * 规格无效会整体返回400，不得用客户端金额兜底。请求数量和ID合法性
     * 由共享请求对象及商品服务共同校验。</p>
     *
     * @param request 窗口及待核价的菜品选项行
     * @return 商品核价响应
     */
    @PostMapping("/internal/products/quote")
    ApiResponse<ProductQuoteResponse> quote(
            @RequestBody ProductQuoteRequest request
    );

    /**
     * 宽松批量核价：允许部分行不可售，逐行给出结论与原因。
     *
     * <p>与 {@link #quote(ProductQuoteRequest)} 的分工必须守住：</p>
     * <ul>
     *   <li>下单链路只用严格核价——它用 400 拒绝非法规格，这是订单正确性的一部分；</li>
     *   <li>宽松核价只用于"需要逐项失败原因"的场景（如再来一单），
     *       调用方拿到不可售行后跳过该行，绝不能用它替代下单前的严格核价。</li>
     * </ul>
     *
     * <p>两者共用同一份商品库与同一套规格判定，不做第二套规则；
     * 宽松只在"聚合方式"上不同（逐行结论 vs 整批 400）。</p>
     *
     * @param request 窗口及逐行菜品选项；行数与字段合法性由商品服务逐行判定
     * @return 窗口状态与逐行结论
     */
    @PostMapping("/internal/products/quote/batch-diagnostic")
    ApiResponse<ProductQuoteDiagnosticResponse> diagnoseQuote(
            @RequestBody ProductQuoteDiagnosticRequest request
    );

    /**
     * 宽松核价的服务间版本，供没有学生会话的服务端补偿流程使用。
     *
     * <p>与 {@link #diagnoseQuote(ProductQuoteDiagnosticRequest)} 共用同一份核价实现与判定规则，
     * 差别只在鉴权方式：服务端发起的超时回灌没有用户 Bearer Token，只能用共享内部令牌。
     * 调用方不得用它替代下单前的严格核价。</p>
     *
     * @param request 窗口及逐行菜品选项
     * @param token   服务间共享内部令牌
     * @return 窗口状态与逐行结论
     */
    @PostMapping("/internal/products/quote/batch-diagnostic-internal")
    ApiResponse<ProductQuoteDiagnosticResponse> diagnoseQuoteForRestore(
            @RequestBody ProductQuoteDiagnosticRequest request,
            @RequestHeader("X-Internal-Token") String token
    );
}
