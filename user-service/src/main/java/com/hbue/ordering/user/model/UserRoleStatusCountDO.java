package com.hbue.ordering.user.model;

import lombok.Data;

/**
 * 账号目录按角色与状态分组的计数行。
 *
 * <p>只用于系统管理员账号汇总接口的中间结果：数据库按
 * {@code (role_code, status)} 分组后，由业务层在内存中累加出总数、启用数、
 * 封禁数、管理角色数以及各角色分布。该对象不对外返回，也不包含任何账号
 * 明细或邮箱等敏感字段。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Data
public class UserRoleStatusCountDO {

    /**
     * 角色编码；历史脏数据可能为空。
     */
    private String roleCode;

    /**
     * 账号状态：1 启用，0 封禁。
     */
    private Integer status;

    /**
     * 该角色与状态组合下的账号数量。
     */
    private Long total;
}
