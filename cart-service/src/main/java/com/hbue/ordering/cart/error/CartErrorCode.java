package com.hbue.ordering.cart.error;

import com.hbue.ordering.common.core.error.ErrorCode;

/**
 * 购物车业务错误码。
 *
 * <p>加购是学生每天重复最多的写操作，失败原因却集中在同一句提示里：
 * 「窗口、菜品或所选规格不存在、已停用或不可售」。三种原因对应的动作完全不同——
 * 规格失效要重新打开规格弹层、窗口停业要回首页换窗口、菜品下架要刷新菜单，
 * 学生无法从一句话里判断，只能反复试。本枚举把这三条拆开。</p>
 *
 * <p>收录标准与订单域一致：<b>调用方知道码之后会采取不同动作</b>。</p>
 *
 * <ul>
 *   <li>{@link #SELECTION_EXPIRED}：重新选规格，而不是换菜品；</li>
 *   <li>{@link #WINDOW_CLOSED}：整个窗口不可用，页面应退回首页；</li>
 *   <li>{@link #PRODUCT_UNAVAILABLE}：单道菜不可售，刷新菜单后其它菜仍可点；</li>
 *   <li>{@link #CART_FULL}／{@link #QUANTITY_EXCEEDED}：先删减再加，重试无用；</li>
 *   <li>{@link #ITEM_NOT_FOUND}：该行已被并发删除（如另一端结算清理），刷新购物车即可。</li>
 * </ul>
 *
 * <p>刻意不收录：</p>
 *
 * <ul>
 *   <li><b>路径参数非法</b>（窗口/菜品 ID 非正、规格键格式错误、勾选状态为空）：客户端构造请求
 *       出错，学生无法处置，继续用 {@code COMMON_400}。</li>
 *   <li><b>商品服务不可用 / 核价响应畸形</b>：服务故障，用 {@code COMMON_503} 让学生重试，
 *       编业务码只会掩盖故障。</li>
 * </ul>
 *
 * <p>状态段全部用 409 而非 400：这些失败都是「请求本身合法，但商品或购物车当前状态不允许」。
 * 也不能用 401——学生端 {@code common/http.uts} 见到 401 会判定登录失效并清空凭据。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
public enum CartErrorCode implements ErrorCode {

    /**
     * 目标行已不存在，通常由另一端的删除或结算清理造成。
     *
     * <p>前端拿到此码应重新拉取购物车，而不是提示「操作失败」让用户干瞪眼。</p>
     */
    ITEM_NOT_FOUND("CART_404_01", "购物车中已没有该菜品，请刷新后重试", 404),

    /**
     * 所选规格组合已失效（选项被删除、库存为零或组合不再可售）。
     *
     * <p>学生要做的动作是重新选择规格，而不是放弃这道菜——两者在菜单页的表现完全不同。</p>
     */
    SELECTION_EXPIRED("CART_409_01", "所选规格已失效，请重新选择", 409),

    /**
     * 窗口已停业、被删除或不在营业状态。
     *
     * <p>整窗口不可用，继续在该窗口点单不会成功，前端应引导返回首页换窗口。</p>
     */
    WINDOW_CLOSED("CART_409_02", "该窗口已停业或不存在，请返回首页重新选择", 409),

    /**
     * 菜品已下架、售罄或不属于当前窗口。
     */
    PRODUCT_UNAVAILABLE("CART_409_03", "该菜品已下架或暂不可售，请刷新菜单", 409),

    /**
     * 购物车菜品（规格行）种类数达到上限。
     */
    CART_FULL("CART_409_04", "购物车菜品种类已达上限，请先结算或删除部分菜品", 409),

    /**
     * 累加后的数量超过单品上限。
     *
     * <p>与「单次加购数量越界」不同：后者是客户端参数错误，这里是与购物车现有数量的冲突，
     * 学生减量后可以继续加购。</p>
     */
    QUANTITY_EXCEEDED("CART_409_05", "菜品数量超出购物车上限，请减少数量", 409),

    /**
     * 再来一单要替换本窗口购物车，但请求未声明已获得顾客同意。
     *
     * <p>这个码不是错误，而是一次"需要确认"的往返：响应体带 {@code existingItemCount}，
     * 前端据此弹「购物车里有 2 个菜，会替换为本单的菜」；顾客同意后带
     * {@code confirmed=true} 重提即可。</p>
     *
     * <p>为什么由服务端判定而不是前端自己判断购物车空不空：前端手里的列表可能是旧的
     * （另一台设备刚加过、或在店铺页加完没刷新），只有购物车服务知道该窗口此刻真有几条。
     * 前端自行判断会出现"以为空车、实际被清空"的静默误删。</p>
     */
    REPLACE_CONFIRM_REQUIRED("CART_409_06", "购物车已有商品，再来一单会替换为本单的菜品", 409),

    /**
     * 该订单当前状态不允许再来一单。
     *
     * <p>只拒绝待支付：同一单还没付，再下一单只会制造两笔待支付订单；
     * 已完成、已取消、已退款、制作中等状态都允许。</p>
     */
    ORDER_NOT_REORDERABLE("CART_409_07", "该订单当前状态不支持再来一单", 409);

    /**
     * 稳定的错误码字符串。
     */
    private final String code;

    /**
     * 默认中文提示。
     */
    private final String message;

    /**
     * 该错误码对应的 HTTP 状态码，必须与码值中的状态段一致。
     */
    private final int httpStatus;

    /**
     * 创建购物车业务错误码。
     *
     * @param code       错误码字符串
     * @param message    默认提示
     * @param httpStatus 该错误码对应的 HTTP 状态码
     */
    CartErrorCode(String code, String message, int httpStatus) {
        this.code = code;
        this.message = message;
        this.httpStatus = httpStatus;
    }

    /**
     * 获取错误码字符串。
     *
     * @return 错误码
     */
    @Override
    public String code() {
        return code;
    }

    /**
     * 获取默认提示。
     *
     * @return 默认中文提示
     */
    @Override
    public String message() {
        return message;
    }

    /**
     * 获取该错误码对应的 HTTP 状态码。
     *
     * @return HTTP 状态码
     */
    @Override
    public int httpStatus() {
        return httpStatus;
    }
}
