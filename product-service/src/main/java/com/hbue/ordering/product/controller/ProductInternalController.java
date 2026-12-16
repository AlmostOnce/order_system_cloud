package com.hbue.ordering.product.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import com.hbue.ordering.product.api.dto.ProductQuoteDiagnosticRequest;
import com.hbue.ordering.product.api.dto.ProductQuoteDiagnosticResponse;
import com.hbue.ordering.product.api.dto.ProductQuoteRequest;
import com.hbue.ordering.product.api.dto.ProductQuoteResponse;
import com.hbue.ordering.product.api.dto.ProductSearchDocument;
import com.hbue.ordering.product.service.ProductQuoteService;
import com.hbue.ordering.product.service.ProductSearchSourceService;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 仅供后端服务调用的商品核价接口。
 *
 * @author order-system
 * @date 2026-09-28
 */
@RestController
@Tag(name = "内部接口（服务间调用）")
@RequestMapping("/internal/products")
public class ProductInternalController {

    /**
     * 商品核价业务服务。
     */
    private final ProductQuoteService productQuoteService;
    private final ProductSearchSourceService searchSource;
    private final InternalScopeTokenVerifier internalTokenVerifier;

    /**
     * 创建商品核价 Controller。
     *
     * @param productQuoteService 商品核价业务服务
     */
    public ProductInternalController(ProductQuoteService productQuoteService,
                                     ProductSearchSourceService searchSource,
                                     InternalScopeTokenVerifier internalTokenVerifier) {
        this.productQuoteService = productQuoteService;
        this.searchSource = searchSource;
        this.internalTokenVerifier = internalTokenVerifier;
    }

    /**
     * 返回指定窗口和菜品的可下单状态及当前价格。
     *
     * @param request 核价请求
     * @return 商品核价响应
     */
    @PostMapping("/quote")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ApiResponse<ProductQuoteResponse> quote(
            @Valid @RequestBody ProductQuoteRequest request
    ) {
        return ApiResponse.success(productQuoteService.quote(request));
    }

    /**
     * 宽松批量核价：逐行返回可售结论与不可售原因，不因单行非法整批拒绝。
     *
     * <p>用途受限，只给"需要逐项失败原因"的调用方（如再来一单还原购物车条目）。
     * 下单前的核价仍必须走 {@link #quote(ProductQuoteRequest)}，那里用 400 拒绝非法规格。</p>
     *
     * <p>这里刻意不加 {@code @Valid}：若在控制器层就因单行字段非法抛 400，
     * 整批失败，调用方将失去逐项提示的能力，也让"其他几道菜还能加"的信息丢失。
     * 行内合法性由商品服务逐行判定并作为结论返回。</p>
     *
     * @param request 窗口及逐行菜品选项
     * @return 窗口状态与逐行结论
     */
    @PostMapping("/quote/batch-diagnostic")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ApiResponse<ProductQuoteDiagnosticResponse> diagnoseQuote(
            @RequestBody ProductQuoteDiagnosticRequest request
    ) {
        return ApiResponse.success(productQuoteService.diagnose(request));
    }

    /**
     * 服务间宽松核价：供超时关单后的购物车回灌调用。
     *
     * <p>与上面那个端点共用 {@code productQuoteService.diagnose}，核价规则完全一致；
     * 差别只在鉴权。服务端补偿流程没有学生 Bearer Token，改用共享内部令牌，
     * 因此不能复用 {@code @PreAuthorize("hasRole('CUSTOMER')")} 那条入口。</p>
     *
     * @param request 窗口及逐行菜品选项
     * @param token   服务间共享内部令牌
     * @return 窗口状态与逐行结论
     */
    @PostMapping("/quote/batch-diagnostic-internal")
    public ApiResponse<ProductQuoteDiagnosticResponse> diagnoseQuoteForRestore(
            @RequestBody ProductQuoteDiagnosticRequest request,
            @RequestHeader(value = "X-Internal-Token", required = false) String token
    ) {
        internalTokenVerifier.verify(token);
        return ApiResponse.success(productQuoteService.diagnose(request));
    }

    @GetMapping("/search/windows")
    public ApiResponse<List<Long>> searchableWindows(@RequestHeader(value = "X-Internal-Token", required = false) String token) {
        internalTokenVerifier.verify(token);
        return ApiResponse.success(searchSource.searchableWindowIds());
    }

    @GetMapping("/search/windows/{windowId}/documents")
    public ApiResponse<List<ProductSearchDocument>> searchDocuments(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @PathVariable("windowId") Long windowId) {
        internalTokenVerifier.verify(token);
        return ApiResponse.success(searchSource.documents(windowId));
    }

    @GetMapping("/search/windows/{windowId}/products/{productId}")
    public ApiResponse<List<ProductSearchDocument>> searchProduct(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @PathVariable("windowId") Long windowId, @PathVariable("productId") Long productId) {
        internalTokenVerifier.verify(token);
        return ApiResponse.success(searchSource.document(windowId, productId));
    }
}
