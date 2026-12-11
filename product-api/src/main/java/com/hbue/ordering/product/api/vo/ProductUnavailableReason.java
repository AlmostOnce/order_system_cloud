package com.hbue.ordering.product.api.vo;

/**
 * 宽松核价中"该行为什么不可售"的稳定原因码。
 *
 * <p>调用方按原因码映射提示文案与购物车错误码，不要解析 {@code reasonText}。
 * 文案会变，原因码不会。</p>
 *
 * <p>这里没有"库存不足"：核价链路本身不判断库存，库存在下单扣减时裁决。
 * 若在核价给出"售罄"，就会出现"核价说不能买、下单却能买"的矛盾，
 * 因此该原因不在本枚举中，也不伪造。</p>
 *
 * @author order-system
 * @date 2026-12-11
 */
public enum ProductUnavailableReason {

    /**
     * 请求窗口不可用：窗口停用、休息中，或所属餐厅已停用。
     * 该原因出现时整批行都不可售，调用方应整体中止而不是逐项处理。
     */
    WINDOW_INACTIVE,

    /**
     * 该菜品不属于此窗口，或全局已不存在（菜品被删除）。
     */
    NOT_FOUND,

    /**
     * 菜品在窗口内存在，但已下架（{@code sale_status != 1}）。
     */
    DELISTED,

    /**
     * 菜品所在分类已停用，因此菜单不展示、也不应可下单。
     */
    CATEGORY_DISABLED,

    /**
     * 规格非法：选项不属于该菜品、选项已停用、必选组为空、同组多选、
     * 加价配置异常或单价超出系统金额上限。
     */
    SPEC_INVALID,

    /**
     * 请求行本身不合法：菜品 ID 为空/非正数、选项超过 10 项或含重复/非法 ID。
     * 与 {@link #SPEC_INVALID} 分开，便于调用方区分"请求写错了"与"商品变了"。
     */
    INVALID_REQUEST
}
