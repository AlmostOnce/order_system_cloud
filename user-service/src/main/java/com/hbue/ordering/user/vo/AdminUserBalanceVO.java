package com.hbue.ordering.user.vo;

import java.math.BigDecimal;

/**
 * 管理端按账号查询余额的结果。
 *
 * <p>只返回余额与支付密码设置状态，不返回流水、支付密码哈希或任何凭据。
 * 与本人接口 {@link UserBalanceVO} 分开声明，是为了让「管理端可指定账号查询」
 * 这条新增权限有独立契约，避免本人接口的归属约束被顺势放宽。</p>
 *
 * @param balance        账户余额
 * @param payPasswordSet 是否已设置支付密码（未设置时该账号不能使用余额支付）
 * @author order-system
 * @date 2026-12-04
 */
public record AdminUserBalanceVO(
        BigDecimal balance,
        boolean payPasswordSet
) {
}
