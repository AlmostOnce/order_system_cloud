package com.hbue.ordering.user.vo;

/**
 * 账号汇总中的角色分布条目。
 *
 * <p>系统性管理员的账号概览与工作台角色环图按该结构读取数据。角色编码
 * 保持后端原始值，前端负责映射中文名称与展示颜色；计数只包含未软删除
 * 账号，且各条目之和等于汇总总数。</p>
 *
 * @param roleCode 角色编码，取值见 {@code RoleCode}；历史脏数据可能为未知编码
 * @param count    该角色下的账号数量
 * @author order-system
 * @date 2026-12-03
 */
public record AdminUserRoleCountVO(
        String roleCode,
        long count
) {
}
