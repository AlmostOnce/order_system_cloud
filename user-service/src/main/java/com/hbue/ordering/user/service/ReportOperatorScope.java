package com.hbue.ordering.user.service;

import com.hbue.ordering.common.core.role.RoleCode;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 举报受理操作者身份。
 *
 * <p>只承载「谁在操作」与「他是什么角色」这两件事；能看到哪些数据由
 * {@link UserDataScopeService} 的数据范围快照决定，两者必须同时成立：
 * 角色决定能执行哪种动作，数据范围决定能操作哪些对象。</p>
 *
 * <p>不直接读令牌里的角色字符串之外的任何信息，也不缓存范围快照——
 * 范围由受理时现查，保证授权变更立即生效。</p>
 *
 * @param operatorId 操作者内部用户 ID
 * @param roles      操作者持有的角色编码集合
 * @author order-system
 * @date 2026-12-30
 */
public record ReportOperatorScope(Long operatorId, Set<String> roles) {

    /**
     * 依据操作者编号与角色集合创建身份视图。
     *
     * @param operatorId 操作者内部用户 ID
     * @param roles      角色编码集合，可空
     * @return 操作者身份
     */
    public static ReportOperatorScope of(Long operatorId, Collection<String> roles) {
        Set<String> copied = roles == null
                ? Set.of()
                : Set.copyOf(new LinkedHashSet<>(roles));
        return new ReportOperatorScope(operatorId, copied);
    }

    /**
     * 是否为系统管理员：可受理全部举报类型，并独占头像、昵称处置能力。
     *
     * @return 持有 SYSTEM_ADMIN 时返回 true
     */
    public boolean hasSystemAdmin() {
        return hasRole(RoleCode.SYSTEM_ADMIN);
    }

    /**
     * 是否为总经理：可受理全平台的评论类举报。
     *
     * @return 持有 GENERAL_MANAGER 时返回 true
     */
    public boolean hasGeneralManager() {
        return hasRole(RoleCode.GENERAL_MANAGER);
    }

    /**
     * 是否为食堂经理：只可受理来源属于本餐厅的评论类举报。
     *
     * @return 持有 RESTAURANT_MANAGER 时返回 true
     */
    public boolean hasRestaurantManager() {
        return hasRole(RoleCode.RESTAURANT_MANAGER);
    }

    /**
     * 判断是否持有指定角色。
     *
     * @param roleCode 角色枚举
     * @return 持有时返回 true
     */
    private boolean hasRole(RoleCode roleCode) {
        return roles.contains(roleCode.getCode());
    }
}
