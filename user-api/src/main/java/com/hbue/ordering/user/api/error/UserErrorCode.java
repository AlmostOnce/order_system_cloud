package com.hbue.ordering.user.api.error;

import com.hbue.ordering.common.core.error.ErrorCode;

/**
 * 用户资产、支付凭据与注册占用的业务错误码。
 *
 * <p>只收录学生端频发、且学生本人能自行处置的失败：余额不足去充值、
 * 没设支付密码去设置、密码输错看剩余次数、昵称或邮箱被占用后换一个。
 * 账号状态、风控等不可自助的错误不在此列。</p>
 *
 * <p><b>注册冲突必须拆成两个码。</b>注册页有「昵称」「邮箱」两个输入框，
 * 原实现把两种情况合并成「昵称或邮箱已存在」，学生看到提示后不知道该改哪一栏，
 * 前端也无法把错误定位到具体字段。拆开后注册页可以高亮命中的那个输入框。</p>
 *
 * <p>码值格式为「域_HTTP状态_序号」，状态段必须与 {@link #httpStatus()} 一致。</p>
 *
 * <p><b>支付密码错误坚决不用 401。</b>学生端 {@code common/http.uts} 的续期逻辑
 * 只要看到 401 就会刷新令牌并重放请求，把「密码输错」当成「登录过期」处理，
 * 既掩盖真实原因，又白白触发一次令牌轮换。因此这里统一用 409，
 * 与「请求合法但当前状态不允许」的语义一致。</p>
 *
 * <p>支付密码错误次数超限用 429，与学生端已有的「操作过于频繁」提示语义对齐，
 * 前端可以据此显示倒计时而不是普通报错。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
public enum UserErrorCode implements ErrorCode {

    /**
     * 余额不足以支付本单，学生充值后可重试。
     */
    BALANCE_NOT_ENOUGH("USER_409_01", "账户余额不足，请先充值", 409),

    /**
     * 从未设置过支付密码，需先走首次设置流程。
     */
    PAY_PASSWORD_NOT_SET("USER_409_02", "尚未设置支付密码，请先设置后再使用余额", 409),

    /**
     * 支付密码输错；实际提示会带上剩余可试次数。
     */
    PAY_PASSWORD_WRONG("USER_409_03", "支付密码错误", 409),

    /**
     * 密码连续错误次数超限，账户被临时锁定。
     */
    PAY_PASSWORD_LOCKED("USER_429_01", "支付密码错误次数过多，请稍后再试", 429),

    /**
     * 注册时昵称已被其它账号占用，学生需换一个昵称后重试。
     *
     * <p>序号从 10 起跳，与支付凭据类的 01~03 分段，避免两类语义在码表里交错。</p>
     */
    USERNAME_TAKEN("USER_409_10", "该昵称已被使用，请换一个", 409),

    /**
     * 注册时邮箱已被其它账号注册，学生应改用其它邮箱或直接登录。
     *
     * <p>与 {@link #USERNAME_TAKEN} 分开的原因：邮箱冲突时正确动作是「换邮箱或去登录」，
     * 昵称冲突时只是「换昵称」，两者的引导文案与聚焦字段都不同。</p>
     */
    EMAIL_TAKEN("USER_409_11", "该邮箱已被注册，请换一个邮箱或直接登录", 409),

    /**
     * 本人改昵称命中昵称黑名单词条（规范化 + 包含匹配）。
     *
     * <p>统一提示「包含不允许使用的词语」且<b>不回显命中哪个词</b>：
     * 回显命中词等于把词库变成可逐字探测的字典，违规方可以据此拼出绕过词库的昵称。</p>
     */
    NICKNAME_BLOCKED("USER_409_12", "昵称包含不允许使用的词语，请修改", 409),

    /**
     * 本人改昵称形如系统处置标记（'#' + 16 位 hex 结尾）。
     *
     * <p>处置标记是系统对违规账号打的烙印，允许用户自己设置等价形态
     * 就能冒充被处置账号或伪造官方标记，因此直接按格式拒绝。</p>
     */
    NICKNAME_TAG_RESERVED("USER_409_13", "该昵称格式不可用", 409);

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
     * 创建用户资产业务错误码。
     *
     * @param code       错误码字符串
     * @param message    默认提示
     * @param httpStatus 该错误码对应的 HTTP 状态码
     */
    UserErrorCode(String code, String message, int httpStatus) {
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
