package com.hbue.ordering.cart.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 再来一单的请求体。
 *
 * <p>只有两个字段，且都不参与业务计算：</p>
 * <ul>
 *   <li>{@code requestId}：客户端为每次点击生成的唯一值，用于区分"连点/重试"与
 *       "学生真的想再来一次"。它不是业务幂等键（同一订单本来就允许隔天再点），
 *       而是同一次动作的去重键。</li>
 *   <li>{@code confirmed}：学生是否已在确认框里同意"替换本窗口购物车"。
 *       本窗口购物车非空时，缺少该确认的请求会得到 {@code CART_409_06} 而不是静默清空。</li>
 * </ul>
 *
 * <p>菜品、数量、规格一律不从客户端接收：它们来自服务端读取的订单快照，
 * 客户端无法借此往购物车塞入订单里没有的菜。</p>
 *
 * @author order-system
 * @date 2026-12-11
 */
@Data
public class CartReorderRequest {

    /**
     * 客户端生成的动作标识；长度上限防止把任意长字符串写进 Redis Key。
     */
    @NotBlank(message = "请求标识不能为空")
    @Size(max = 64, message = "请求标识过长")
    private String requestId;

    /**
     * 是否已获得"替换本窗口购物车"的确认；为空按未确认处理。
     */
    private Boolean confirmed;
}
