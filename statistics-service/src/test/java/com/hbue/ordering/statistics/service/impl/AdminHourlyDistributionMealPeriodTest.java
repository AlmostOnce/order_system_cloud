package com.hbue.ordering.statistics.service.impl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 时段分布餐次划分的边界测试。
 *
 * <p>餐次区间：早餐 [05:00, 10:00)、午餐 [10:00, 14:00)、晚餐 [16:00, 21:00)、
 * 其余归入其他时段；测试覆盖每个区间的左右端点，防止边界小时被分错餐次。</p>
 *
 * @author order-system
 * @date 2026-12-29
 */
class AdminHourlyDistributionMealPeriodTest {

    /**
     * 验证 0-23 每个小时映射到的餐次下标。
     */
    @Test
    void shouldMapHoursToExpectedMealPeriods() {
        // 其他时段：0-4 点与 14、15、21-23 点。
        for (int hour = 0; hour <= 4; hour++) {
            assertEquals(3, AdminHourlyDistributionServiceImpl.mealPeriodIndex(hour), "hour=" + hour);
        }
        for (int hour : new int[]{14, 15, 21, 22, 23}) {
            assertEquals(3, AdminHourlyDistributionServiceImpl.mealPeriodIndex(hour), "hour=" + hour);
        }
        // 早餐：5-9 点。
        for (int hour = 5; hour <= 9; hour++) {
            assertEquals(0, AdminHourlyDistributionServiceImpl.mealPeriodIndex(hour), "hour=" + hour);
        }
        // 午餐：10-13 点。
        for (int hour = 10; hour <= 13; hour++) {
            assertEquals(1, AdminHourlyDistributionServiceImpl.mealPeriodIndex(hour), "hour=" + hour);
        }
        // 晚餐：16-20 点。
        for (int hour = 16; hour <= 20; hour++) {
            assertEquals(2, AdminHourlyDistributionServiceImpl.mealPeriodIndex(hour), "hour=" + hour);
        }
    }
}
