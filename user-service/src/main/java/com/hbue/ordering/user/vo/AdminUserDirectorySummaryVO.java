package com.hbue.ordering.user.vo;

import java.util.List;

/**
 * 系统管理员账号目录汇总。
 *
 * <p>替代前端逐页拉取游标目录再本地统计的做法：账号总量、启用/封禁数量、
 * 管理角色数量、角色分布和近 7 日新增都由数据库一次聚合返回。统计口径固定
 * 为「未软删除账号」，与账号目录列表一致；已注销并完成匿名化的账号不会计入。</p>
 *
 * <p>该接口只对系统管理员开放，不返回任何账号明细、邮箱或内部主键；
 * 汇总数字可能随账号增删实时变化，前端不应把两次请求的结果做差值推算。</p>
 *
 * @param total     未软删除账号总数
 * @param active    状态为启用的账号数
 * @param banned    状态为封禁的账号数
 * @param management 非顾客角色账号数；含历史遗留的未知角色
 * @param byRole    按角色分组的账号数，管理角色在前；各项之和等于 total
 * @param dailyNew  最近 7 天每日新增，按日期升序，缺失日期补 0
 * @param dailyTotal 最近 7 天每日结束时累积的账号总量，与 dailyNew 等长
 * @author order-system
 * @date 2026-12-03
 */
public record AdminUserDirectorySummaryVO(
        long total,
        long active,
        long banned,
        long management,
        List<AdminUserRoleCountVO> byRole,
        List<AdminUserDailyCountVO> dailyNew,
        List<Long> dailyTotal
) {
}
