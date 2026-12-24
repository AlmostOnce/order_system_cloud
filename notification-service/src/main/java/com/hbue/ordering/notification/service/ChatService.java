package com.hbue.ordering.notification.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.notification.model.ChatConversationDO;
import com.hbue.ordering.notification.dto.AiChatTurnRequest;
import com.hbue.ordering.notification.dto.ChatSendRequest;
import com.hbue.ordering.notification.vo.ChatConversationVO;
import com.hbue.ordering.notification.vo.ChatMessageVO;
import com.hbue.ordering.notification.vo.ChatPageVO;

/**
 * 聊天应用服务契约。调用方只传认证后的内部用户编号，不能采信客户端发送人、角色或窗口归属。
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 */
public interface ChatService extends IService<ChatConversationDO> {
    /**
     * 显式点击联系商家后获取或创建会话。先验证真实订单与用户归属，再依赖订单唯一索引解决并发；支付本身不触发创建。
     */
    ChatConversationVO open(long userId, long orderId);

    /**
     * 读取授权会话及当前可发送状态。历史只读与是否能继续发送分别判断，订单完成不删除已有聊天。
     */
    ChatConversationVO detail(long userId, String uuid);

    /**
     * 按当前用户可访问范围查询游标页。游标属于其他用户时拒绝；额外取一条判断下一页，避免加载全部记录。
     */
    ChatPageVO<ChatConversationVO> page(long userId, String cursor, int size);

    /**
     * 按seq查询历史或断线后的增量。before和after互斥；首屏倒序取最近消息，增量按升序避免跳过中间缺口。
     */
    ChatPageVO<ChatMessageVO> messages(long userId, String uuid, Long before, Long after, int size);

    /**
     * 在会话行锁保护下发送纯文字。先检查已提交的幂等记录，再检查可发送期限和账号限流；重复重试不再次扣配额或增加seq。
     */
    ChatMessageVO send(long userId, ChatSendRequest command);

    /**
     * 提交本人实际阅读位置。水位不能超过已提交最大序号，SQL用GREATEST保证并发请求不会把已读位置回退。
     */
    void read(long userId, String uuid, long seq);

    /**
     * 查询本人当前可见会话的未读总量。店主无直接窗口授权时返回零，不把平台或餐厅范围展开成私人会话。
     */
    long unread(long userId);

    /**
     * 批量筛选在线推送接收者。
     *
     * <p>每条聊天事件只回源一次会话与订单上下文：顾客按订单顾客编号直接命中，店主才回源角色与直接窗口。
     * 用于替代"按连接逐条 canRead"的写法，避免在线连接数把跨服务调用放大为 N 倍。</p>
     *
     * <p>会话不存在、依赖异常或用户授权失败一律不返回该用户，保持 fail-closed 语义。</p>
     *
     * @param conversationUuid 会话公开标识
     * @param userIds          当前在线用户编号集合，允许含重复
     * @return 有权限接收该会话变更信号的用户编号
     */
    java.util.Set<Long> readableUsers(String conversationUuid, java.util.Collection<Long> userIds);

    /**
     * 仅本人消息可在十分钟内撤回，重复撤回幂等返回，已读不限制撤回。
     */
    ChatMessageVO revoke(long userId, String conversationUuid, String messageUuid);

    /**
     * 授权后批量补查已加载消息的撤回状态，最多50条，支持较早历史更新。
     */
    java.util.List<ChatMessageVO> revoked(long userId, String conversationUuid, java.util.List<String> messageUuids);

    /**
     * 创建或获取该用户的 AI 助手会话。AI 会话没有订单，靠会话类型与归属顾客识别。
     *
     * @param customerId       归属顾客内部编号
     * @param conversationUuid 期望的会话公开标识，由 AI 服务生成
     * @return 会话公开标识
     */
    String openAiConversation(long customerId, String conversationUuid);

    /**
     * 写入一轮 AI 对话（用户提问与模型回答），由 AI 服务的投递任务调用。
     *
     * @param customerId 归属顾客内部编号
     * @param request    本轮内容与元数据
     */
    void appendAiTurn(long customerId, AiChatTurnRequest request);

    /**
     * 清空某顾客在通知侧的 AI 展示会话与消息。
     *
     * <p>同时删除消息、已读水位、待投递事件与会话行；会话不存在时幂等返回 0。</p>
     *
     * @param customerId 归属顾客内部编号
     * @return 删除的 AI 会话数量（0 或 1）
     */
    int clearAiHistory(long customerId);

    /**
     * 清理最近消息时间早于截止时间的 AI 助手会话与消息。
     *
     * <p>供定时留存清理任务分批调用；只处理 AI 会话，不影响订单聊天。</p>
     *
     * @param cutoff 留存截止时间
     * @param limit  单批上限
     * @return 清理的 AI 会话数量
     */
    int purgeExpiredAiHistory(java.time.LocalDateTime cutoff, int limit);
}
