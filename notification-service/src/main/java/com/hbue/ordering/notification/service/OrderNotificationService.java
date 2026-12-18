package com.hbue.ordering.notification.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.notification.model.NotificationDO;
import com.hbue.ordering.notification.messaging.OrderNotificationEvent;

/**
 * 订单通知事件处理契约。只消费已经由订单服务确认提交的业务事件，保持接收用户与来源事件幂等。
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 */
public interface OrderNotificationService extends IService<NotificationDO> {
    /**
     * 幂等持久化已提交的订单状态事件。注册事务提交后的提示回调；只有确认为同事件重投才吸收唯一键异常。
     */
    void accept(OrderNotificationEvent event);
}
