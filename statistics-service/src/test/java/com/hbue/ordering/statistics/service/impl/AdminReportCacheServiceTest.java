package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.common.redis.RedisOperationsService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 管理端报表短时缓存键生成的单元测试。
 *
 * <p>覆盖关闭缓存返回空键、键包含版本号与命名空间、相同输入稳定命中同一键、
 * 范围指纹或参数变化产生不同键；不启动 Spring 容器、不连接 Redis。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
class AdminReportCacheServiceTest {

    /**
     * 关闭缓存时不生成键，调用方据此跳过缓存。
     */
    @Test
    void disabledCacheReturnsNullKey() {
        AdminReportCacheService cache = new AdminReportCacheService(mock(RedisOperationsService.class), null,
                false, 60);

        assertNull(cache.key("sales-report", "ALL", "DAY"));
    }

    /**
     * 相同命名空间、范围指纹与参数生成稳定且带版本号的键；参数或指纹变化则键不同。
     */
    @Test
    void keyIncludesVersionAndIsStable() {
        RedisOperationsService redis = mock(RedisOperationsService.class);
        when(redis.getValue(AdminReportCacheService.VERSION_KEY)).thenReturn("5");
        AdminReportCacheService cache = new AdminReportCacheService(redis, null, true, 60);

        String first = cache.key("sales-report", "w=-;q=ALL;r=", "DAY", "PREVIOUS", "2026-12-01T00:00", "2026-12-02T00:00");
        String second = cache.key("sales-report", "w=-;q=ALL;r=", "DAY", "PREVIOUS", "2026-12-01T00:00", "2026-12-02T00:00");
        String otherScope = cache.key("sales-report", "w=-;q=1,2,;r=", "DAY", "PREVIOUS", "2026-12-01T00:00", "2026-12-02T00:00");
        String otherBucket = cache.key("sales-report", "w=-;q=ALL;r=", "WEEK", "PREVIOUS", "2026-12-01T00:00", "2026-12-02T00:00");

        assertEquals(first, second);
        assertTrue(first.startsWith("statistics:report:cache:5:sales-report:"));
        assertNotEquals(first, otherScope);
        assertNotEquals(first, otherBucket);
        assertNull(cache.get(null, String.class));
    }
}
