package com.hbue.ordering.notification.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.notification.model.NotificationDO;
import com.hbue.ordering.notification.vo.NotificationConversationVO;
import com.hbue.ordering.notification.vo.NotificationPageVO;

import java.util.List;

/**
 * 本人通知查询与阅读契约。接口只操作认证用户的通知，不提供跨用户批量已读入口。
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 */
public interface NotificationService extends IService<NotificationDO> {
    /**
     * 按当前用户可访问范围查询游标页。游标属于其他用户时拒绝；额外取一条判断下一页，避免加载全部记录。
     */
    NotificationPageVO page(long userId, String cursor, int limit);

    /**
     * 查询当前用户的系统通知会话。
     *
     * <p>会话是否存在由后端根据历史通知决定，前端不再硬编码空会话；
     * 没有历史通知时返回空列表。</p>
     *
     * @param userId 当前认证用户内部编号
     * @return 系统会话列表
     */
    List<NotificationConversationVO> conversations(long userId);

    /**
     * 查询当前用户尚未阅读的系统通知数，与商家聊天未读独立存储，前端合并展示红点。
     */
    long unreadCount(long userId);

    /**
     * 确认通知属于本人后标记已读；不存在与他人通知统一拒绝，不让客户端指定接收人。
     */
    void markRead(long userId, String notificationId);

    /**
     * 只更新当前认证用户的全部系统通知，不改变商家聊天的独立阅读水位。
     */
    void markAllRead(long userId);
}
