package com.hbue.ordering.cart.controller;

import com.hbue.ordering.cart.dto.request.CartItemAddRequest;
import com.hbue.ordering.cart.dto.request.CartItemCheckedRequest;
import com.hbue.ordering.cart.dto.request.CartItemQuantityRequest;
import com.hbue.ordering.cart.dto.request.CartReorderRequest;
import com.hbue.ordering.cart.service.CartReorderService;
import com.hbue.ordering.cart.service.CartService;
import com.hbue.ordering.cart.vo.CartReorderVO;
import com.hbue.ordering.cart.vo.CartVO;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

/**
 * 顾客购物车 HTTP 入口，接收请求并调用 Service，不直接访问 Redis 或商品服务。
 *
 * <p>请求 DTO 只接收菜品、数量或勾选状态，所有操作的用户 ID 均来自已验证 JWT；
 * 前端无法通过请求体或查询参数操作其它用户的购物车。</p>
 *
 * @author order-system
 * @date 2026-10-17
 */
@RestController
@RequestMapping("/cart")
@Tag(name = "购物车接口")
public class CartController {

    /**
     * 购物车业务服务契约。
     */
    private final CartService cartService;

    /**
     * 再来一单业务服务；与购物车主服务分离，避免替换语义混进累加语义。
     */
    private final CartReorderService cartReorderService;

    /**
     * 创建购物车控制器。
     *
     * @param cartService        购物车业务服务
     * @param cartReorderService 再来一单业务服务
     */
    public CartController(CartService cartService, CartReorderService cartReorderService) {
        this.cartService = cartService;
        this.cartReorderService = cartReorderService;
    }

    /**
     * 检查顾客请求是否已通过网关路由和本服务的身份、角色校验。
     *
     * @return 统一格式的服务运行提示
     */
    @GetMapping("/ping")
    public ApiResponse<String> ping() {
        // 此接口经过实际安全过滤链；返回成功表示本服务已接受当前顾客身份。
        return ApiResponse.success("cart-service is running");
    }

    /**
     * 查询当前顾客的购物车，展示当前价格与失效项。
     *
     * @param jwt 已通过资源服务器校验的用户令牌
     * @return 按窗口分组的购物车
     */
    @GetMapping
    public ApiResponse<CartVO> getCart(@AuthenticationPrincipal Jwt jwt) {
        // 身份只从 JWT 读取，Service 负责核价和金额聚合。
        return ApiResponse.success(cartService.getCart(userId(jwt)));
    }

    /**
     * 添加指定窗口的菜品，重复提交会继续累加数量。
     *
     * @param jwt      当前用户令牌
     * @param windowId 窗口 ID
     * @param request  菜品和增加数量
     * @return 写入成功响应，客户端可重新 GET 取得当前展示数据
     */
    @PostMapping("/windows/{windowId}/items")
    public ApiResponse<Void> addItem(@AuthenticationPrincipal Jwt jwt,
                                     @PathVariable("windowId") Long windowId,
                                     @Valid @RequestBody CartItemAddRequest request) {
        cartService.addItem(userId(jwt), windowId, request);
        return ApiResponse.success(null);
    }

    /**
     * 设置已有条目的目标数量，不以零表示删除。
     *
     * @param jwt       当前用户令牌
     * @param windowId  窗口 ID
     * @param productId 菜品 ID
     * @param request   目标数量
     * @return 更新成功响应
     */
    @PutMapping("/windows/{windowId}/items/{productId}")
    public ApiResponse<Void> updateQuantity(@AuthenticationPrincipal Jwt jwt,
                                            @PathVariable("windowId") Long windowId, @PathVariable("productId") Long productId,
                                            @Valid @RequestBody CartItemQuantityRequest request) {
        cartService.updateQuantity(userId(jwt), windowId, productId, request.getQuantity());
        return ApiResponse.success(null);
    }

    /**
     * 设置某一规格行的目标数量；selectionKey 由购物车响应返回，不能以菜品 ID 推断具体规格。
     *
     * @param jwt          当前顾客令牌
     * @param windowId     窗口编号
     * @param productId    菜品编号
     * @param selectionKey 商品服务生成的规范规格组合键
     * @param request      目标数量
     * @return 更新成功响应
     */
    @PutMapping("/windows/{windowId}/items/{productId}/selections/{selectionKey}")
    public ApiResponse<Void> updateSelectionQuantity(@AuthenticationPrincipal Jwt jwt,
                                                     @PathVariable("windowId") Long windowId, @PathVariable("productId") Long productId,
                                                     @PathVariable("selectionKey") String selectionKey,
                                                     @Valid @RequestBody CartItemQuantityRequest request) {
        cartService.updateQuantity(userId(jwt), windowId, productId, selectionKey, request.getQuantity());
        return ApiResponse.success(null);
    }

    /**
     * 修改已有条目的勾选状态。
     *
     * @param jwt       当前用户令牌
     * @param windowId  窗口 ID
     * @param productId 菜品 ID
     * @param request   勾选状态，false 为合法值
     * @return 更新成功响应
     */
    @PatchMapping("/windows/{windowId}/items/{productId}/checked")
    public ApiResponse<Void> updateChecked(@AuthenticationPrincipal Jwt jwt,
                                           @PathVariable("windowId") Long windowId, @PathVariable("productId") Long productId,
                                           @Valid @RequestBody CartItemCheckedRequest request) {
        cartService.updateChecked(userId(jwt), windowId, productId, request.getChecked());
        return ApiResponse.success(null);
    }

    /**
     * 修改某一规格行的结算勾选状态；每个选择组合彼此独立。
     *
     * @param jwt          当前顾客令牌
     * @param windowId     窗口编号
     * @param productId    菜品编号
     * @param selectionKey 商品服务生成的规范规格组合键
     * @param request      勾选状态
     * @return 更新成功响应
     */
    @PatchMapping("/windows/{windowId}/items/{productId}/selections/{selectionKey}/checked")
    public ApiResponse<Void> updateSelectionChecked(@AuthenticationPrincipal Jwt jwt,
                                                    @PathVariable("windowId") Long windowId, @PathVariable("productId") Long productId,
                                                    @PathVariable("selectionKey") String selectionKey,
                                                    @Valid @RequestBody CartItemCheckedRequest request) {
        cartService.updateChecked(userId(jwt), windowId, productId, selectionKey, request.getChecked());
        return ApiResponse.success(null);
    }

    /**
     * 删除单个菜品，重复删除不会报错。
     *
     * @param jwt       当前用户令牌
     * @param windowId  窗口 ID
     * @param productId 菜品 ID
     * @return 删除成功响应
     */
    @DeleteMapping("/windows/{windowId}/items/{productId}")
    public ApiResponse<Void> removeItem(@AuthenticationPrincipal Jwt jwt,
                                        @PathVariable("windowId") Long windowId, @PathVariable("productId") Long productId) {
        cartService.removeItem(userId(jwt), windowId, productId);
        return ApiResponse.success(null);
    }

    /**
     * 删除一项指定规格的菜品，不会误删同一道菜的其它选择组合。
     *
     * @param jwt          当前顾客令牌
     * @param windowId     窗口编号
     * @param productId    菜品编号
     * @param selectionKey 商品服务生成的规范规格组合键
     * @return 删除成功响应
     */
    @DeleteMapping("/windows/{windowId}/items/{productId}/selections/{selectionKey}")
    public ApiResponse<Void> removeSelection(@AuthenticationPrincipal Jwt jwt,
                                             @PathVariable("windowId") Long windowId, @PathVariable("productId") Long productId,
                                             @PathVariable("selectionKey") String selectionKey) {
        cartService.removeItem(userId(jwt), windowId, productId, selectionKey);
        return ApiResponse.success(null);
    }

    /**
     * 清空一个窗口，保留用户其它窗口的菜品。
     *
     * @param jwt      当前用户令牌
     * @param windowId 窗口 ID
     * @return 清空成功响应
     */
    @DeleteMapping("/windows/{windowId}")
    public ApiResponse<Void> clearWindow(@AuthenticationPrincipal Jwt jwt,
                                         @PathVariable("windowId") Long windowId) {
        cartService.clearWindow(userId(jwt), windowId);
        return ApiResponse.success(null);
    }

    /**
     * 再来一单：用订单快照里的菜品整体替换订单所属窗口的购物车。
     *
     * <p>接口只接收 {@code requestId} 与 {@code confirmed}，菜品、数量与规格全部由服务端从
     * 订单快照读取，客户端无法借这个入口往购物车塞入订单里没有的菜。</p>
     *
     * <p>三种非 200 结果都是正常的业务流程，不是故障：</p>
     * <ul>
     *   <li>{@code CART_409_06}：本窗口购物车已有商品，需确认替换；文案里带条数，
     *       前端直接展示并让顾客选择"取消/替换"；</li>
     *   <li>{@code CART_409_07}：订单待支付，不支持再来一单；</li>
     *   <li>{@code CART_409_02}：窗口已停业，整批中止且购物车未被清空。</li>
     * </ul>
     *
     * @param jwt     当前顾客令牌
     * @param orderId 当前顾客自己的订单 ID
     * @param request 动作标识与替换确认
     * @return 写入与失败明细
     */
    @PostMapping("/orders/{orderId}/reorder")
    public ApiResponse<CartReorderVO> reorder(@AuthenticationPrincipal Jwt jwt,
                                              @PathVariable("orderId") Long orderId,
                                              @Valid @RequestBody CartReorderRequest request) {
        return ApiResponse.success(cartReorderService.reorder(userId(jwt), orderId, request));
    }

    /**
     * 将经过验签的 JWT sub 转为正整数用户 ID，避免畸形身份引发内部 500。
     *
     * @param jwt 已认证 JWT
     * @return 当前用户 ID
     * @throws BusinessException sub 缺失、非数字或非正数时返回 401
     */
    private Long userId(Jwt jwt) {
        try {
            // 验签证明令牌来源可信，业务仍需确认 sub 符合用户主键的格式约定。
            long id = Long.parseLong(jwt.getSubject());
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException exception) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "登录用户身份无效");
        }
        throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "登录用户身份无效");
    }
}
