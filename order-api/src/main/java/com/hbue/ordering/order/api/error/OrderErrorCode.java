package com.hbue.ordering.order.api.error;

import com.hbue.ordering.common.core.error.ErrorCode;

/**
 * 订单业务错误码。
 *
 * <p>定义在契约模块中，供 order-service 抛出、学生端与店主端按码分支共用。
 * 只收录<b>调用方知道码之后会采取不同动作</b>的失败，这是本枚举唯一的收录标准：</p>
 *
 * <ul>
 *   <li>{@link #ORDER_STATUS_CHANGED}／{@link #REFUND_STATUS_CHANGED}：页面数据已过期，
 *       前端应当重新拉取而不是原地重试，因此必须与「参数错误」区分开；</li>
 *   <li>{@link #ORDER_NOT_CANCELLABLE}：订单已进入支付或履约，前端要改为引导申请退款；</li>
 *   <li>{@link #PAYMENT_EXPIRED}：支付入口应当关闭，继续让用户输密码只会白输；</li>
 *   <li>{@link #REFUND_WINDOW_EXPIRED}：售后入口应当隐藏，重试永远不会成功；</li>
 *   <li>{@link #REFUND_QUANTITY_INSUFFICIENT}：可退数量已被其它申请占用，需要刷新份数。</li>
 * </ul>
 *
 * <p>刻意不收录的情况：</p>
 *
 * <ul>
 *   <li><b>取餐码核销失败</b>：{@code OrderPickupServiceImpl} 有意让「码不存在」「越权窗口」
 *       返回同一条提示，防止通过差异响应枚举 6 位取餐码。给它们编不同的码会直接破坏这层防护，
 *       店主读现成文案即可。</li>
 *   <li><b>金额快照不一致、分摊不守恒、Outbox 与回执不匹配</b>：这些是系统自身的缺陷，
 *       用户无论如何操作都解决不了，给它们编业务码只会让码表变脏，继续走通用码并由告警处理更合适。</li>
 * </ul>
 *
 * <p>码值格式为「域_HTTP状态_序号」，状态段必须与 {@link #httpStatus()} 一致，
 * 不一致会被 {@code ErrorCodeConventionTest} 判为失败。</p>
 *
 * <p>状态段选择的理由：订单域的业务失败几乎都是「请求合法但订单当前状态不允许」，
 * 属于冲突（409）而非参数错误（400）。用 401 更危险——学生端 {@code sendWithRefresh}
 * 见到 401 会判定登录失效并清空凭据，把「订单状态变了」当成「登录过期」。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
public enum OrderErrorCode implements ErrorCode {

    /**
     * 订单不存在，或不属于当前用户。
     *
     * <p>越权访问也归入此码，不单独区分「无权查看」，避免通过错误码探测他人订单是否存在。
     * 前端拿到此码应退回订单列表，而不是停留在空白详情页。</p>
     */
    ORDER_NOT_FOUND("ORDER_404_01", "订单不存在或已被删除", 404),

    /**
     * 订单已支付或已进入履约，顾客不能再自行取消。
     *
     * <p>与 {@link #ORDER_STATUS_CHANGED} 的区别：这里的状态是确定的、可解释的，
     * 前端应当明确告诉用户「已经付过款了」，并引导走售后而不是让用户反复点取消。</p>
     */
    ORDER_NOT_CANCELLABLE("ORDER_409_01", "订单已支付或已结束，无法取消", 409),

    /**
     * 并发或超时导致页面持有的订单状态已过期。
     *
     * <p>前端唯一正确的动作是重新拉取订单；原地重试会再次撞上同一个冲突。</p>
     */
    ORDER_STATUS_CHANGED("ORDER_409_02", "订单状态已变化，请刷新后重试", 409),

    /**
     * 订单已超过支付截止时间，继续支付不会成功。
     */
    PAYMENT_EXPIRED("ORDER_409_03", "订单已超过支付期限", 409),

    /**
     * 当前订单状态不在可申请售后的范围内。
     */
    ORDER_NOT_REFUNDABLE("ORDER_409_04", "当前订单状态不支持申请退款", 409),

    /**
     * 已超过完成后 72 小时的售后申请期限。
     *
     * <p>这是个确定性拒绝，重试永远不会成功，前端应当收起售后入口。</p>
     */
    REFUND_WINDOW_EXPIRED("ORDER_409_05", "已超过完成后 72 小时的售后申请期限", 409),

    /**
     * 申请份数超过该行尚未被其它申请占用的可退份数。
     */
    REFUND_QUANTITY_INSUFFICIENT("ORDER_409_06", "可退款数量不足，请刷新后重试", 409),

    /**
     * 退款申请的状态已被其它操作推进，页面数据过期。
     */
    REFUND_STATUS_CHANGED("ORDER_409_07", "退款状态已变化，请刷新后重试", 409),

    /**
     * 订单当前状态不提供取餐码（待支付、已取消、已退款等）。
     */
    PICKUP_NOT_AVAILABLE("ORDER_409_08", "当前订单不能获取取餐码", 409),

    /**
     * 全部份数均已批准退款，没有可领取的菜品。
     */
    ALL_ITEMS_REFUNDED("ORDER_409_09", "全部菜品已退款，无需取餐", 409);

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
     * 创建订单业务错误码。
     *
     * @param code       错误码字符串
     * @param message    默认提示
     * @param httpStatus 该错误码对应的 HTTP 状态码
     */
    OrderErrorCode(String code, String message, int httpStatus) {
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
