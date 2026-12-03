package com.hbue.ordering.user.model;

import lombok.Data;

/**
 * 账号目录按注册日期分组的每日新增计数行。
 *
 * <p>只统计查询区间内的新建账号，用于系统管理员工作台的「近 7 日新增」
 * 趋势。日期由数据库按 {@code created_at} 格式化输出，业务层负责补齐
 * 没有新增的日期并计算累计总量；该对象不对外返回。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Data
public class UserDailyNewCountDO {

    /**
     * 注册日期，格式为 {@code yyyy-MM-dd}。
     */
    private String day;

    /**
     * 当天新增的账号数量。
     */
    private Long total;
}
