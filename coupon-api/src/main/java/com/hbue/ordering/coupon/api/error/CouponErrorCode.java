package com.hbue.ordering.coupon.api.error;

import com.hbue.ordering.common.core.error.ErrorCode;

/**
 * 优惠券业务错误码。
 *
 * <p>定义在契约模块中，供 coupon-service 抛出、order-service 透传、学生端按码分支共用。
 * 只收录<b>学生本人能够自行修正</b>的失败：换一张券、加购到门槛、等券生效或去领别的券。
 * 管理端的模板状态流转、内部流水一致性等错误不在此列——那些用户无从处置，
 * 继续走通用码即可，多造码只会让码表变脏。</p>
 *
 * <p>码值格式为「域_HTTP状态_序号」，状态段必须与 {@link #httpStatus()} 一致，
 * 不一致会被 {@code ErrorCodeConventionTest} 判为失败。</p>
 *
 * <p>为什么状态段全部是 409：这些失败都是「请求本身合法，但券的当前状态不允许」，
 * 属于冲突而非参数错误。用 400 会让前端误以为是自己的请求格式有问题，
 * 用 401 更危险——学生端 {@code sendWithRefresh} 见到 401 会判定登录失效并清空凭据。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
public enum CouponErrorCode implements ErrorCode {

    /**
     * 同一用户重复领取同一张券。
     */
    COUPON_ALREADY_CLAIMED("COUPON_409_01", "你已领取过这张优惠券", 409),

    /**
     * 券已发完或已停止发放，学生换一张券即可。
     */
    COUPON_SOLD_OUT("COUPON_409_02", "这张优惠券已被领完", 409),

    /**
     * 券已被使用、正被其它订单锁定或已撤销。
     */
    COUPON_UNAVAILABLE("COUPON_409_03", "该优惠券已使用或正被其它订单占用", 409),

    /**
     * 券已过期，需要重新领取。
     */
    COUPON_EXPIRED("COUPON_409_04", "该优惠券已过期", 409),

    /**
     * 订单金额未达到券的使用门槛，学生加购后可继续使用。
     */
    COUPON_THRESHOLD_NOT_MET("COUPON_409_05", "订单金额未达到该优惠券的使用门槛", 409),

    /**
     * 券不适用于当前档口，学生换券即可。
     */
    COUPON_WINDOW_MISMATCH("COUPON_409_06", "该优惠券不适用于当前档口", 409),

    /**
     * 券被管理员停止使用，学生只能换券。
     */
    COUPON_DISABLED("COUPON_409_07", "该优惠券已停止使用", 409),

    /**
     * 券当前不处于可领取状态（未开始或已结束）。
     */
    COUPON_NOT_CLAIMABLE("COUPON_409_08", "该优惠券当前不可领取", 409);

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
     * 创建优惠券业务错误码。
     *
     * @param code       错误码字符串
     * @param message    默认提示
     * @param httpStatus 该错误码对应的 HTTP 状态码
     */
    CouponErrorCode(String code, String message, int httpStatus) {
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
