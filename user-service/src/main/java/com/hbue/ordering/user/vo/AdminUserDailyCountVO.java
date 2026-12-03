package com.hbue.ordering.user.vo;

/**
 * 账号汇总中的每日新增条目。
 *
 * <p>日期按服务器本地时区格式化为 {@code yyyy-MM-dd}，只覆盖最近 7 天
 * （含当天）。没有新增账号的日期也会返回 {@code count = 0}，保证前端
 * 折线图的横轴固定为 7 个点，不需要自行补点。</p>
 *
 * @param date  日期，格式为 {@code yyyy-MM-dd}
 * @param count 当天新增的账号数量
 * @author order-system
 * @date 2026-12-03
 */
public record AdminUserDailyCountVO(
        String date,
        long count
) {
}
