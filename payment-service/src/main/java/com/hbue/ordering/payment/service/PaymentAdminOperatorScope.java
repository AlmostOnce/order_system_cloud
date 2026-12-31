package com.hbue.ordering.payment.service;

import com.hbue.ordering.common.core.role.RoleCode;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 管理端支付只读查询的操作者身份。
 *
 * <p>只承载「谁在操作」与「他是什么角色」；能看到哪些订单由数据范围快照决定，
 * 两者必须同时成立。</p>
 *
 * <p>系统管理员是平台级技术角色，按 2026-12-30 决策 D4 与举报受理同一口径，
 * 不受业务数据范围约束；总经理仍按数据范围判定。</p>
 *
 * @param operatorId 操作者内部用户 ID
 * @param roles      操作者持有的角色编码集合
 * @author order-system
 * @date 2026-12-30
 */
public record PaymentAdminOperatorScope(Long operatorId, Set<String> roles) {

    /**
     * 依据操作者编号与角色集合创建身份视图。
     *
     * @param operatorId 操作者内部用户 ID
     * @param roles      角色编码集合，可空
     * @return 操作者身份
     */
    public static PaymentAdminOperatorScope of(Long operatorId, Collection<String> roles) {
        Set<String> copied = roles == null
                ? Set.of()
                : Set.copyOf(new LinkedHashSet<>(roles));
        return new PaymentAdminOperatorScope(operatorId, copied);
    }

    /**
     * 是否为系统管理员：平台级只读权限，不受业务数据范围约束。
     *
     * @return 持有 SYSTEM_ADMIN 时返回 true
     */
    public boolean hasSystemAdmin() {
        return roles.contains(RoleCode.SYSTEM_ADMIN.getCode());
    }
}
