package com.hbue.ordering.notification.mapper;

import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 未读数 SQL 的分类映射约定。
 *
 * <p>未读角标不是简单 COUNT：关闭某类提醒后，该类历史未读仍保留在消息中心，
 * 但不再计入红点。新增通知类型若忘记补 CASE 分支，偏好开关会静默失效，
 * 这里直接钉住商家待办的两个类型，防止映射被删掉。</p>
 */
class NotificationMapperUnreadMappingTest {

    @Test
    void shouldMapMerchantTypesToMerchantPreference() throws NoSuchMethodException {
        Method method = NotificationMapper.class.getMethod("unreadCount", long.class);
        Select select = method.getAnnotation(Select.class);
        assertTrue(select != null, "unreadCount 必须保留 SQL 注解");
        String sql = String.join("\n", select.value());

        assertTrue(sql.contains("WHEN 'MERCHANT_ORDER_NEW' THEN 'MERCHANT'"));
        assertTrue(sql.contains("WHEN 'MERCHANT_REFUND_PENDING' THEN 'MERCHANT'"));
    }
}
