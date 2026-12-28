package com.hbue.ordering.notification.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.RedisOperationsService;
import com.hbue.ordering.notification.dto.AiChatTurnRequest;
import com.hbue.ordering.notification.dto.ChatSendRequest;
import com.hbue.ordering.notification.mapper.ChatConversationMapper;
import com.hbue.ordering.notification.mapper.ChatMessageMapper;
import com.hbue.ordering.notification.mapper.ChatOutboxMapper;
import com.hbue.ordering.notification.model.ChatConversationDO;
import com.hbue.ordering.notification.model.ChatMessageDO;
import com.hbue.ordering.notification.model.ChatOutboxDO;
import com.hbue.ordering.notification.model.NotificationCategory;
import com.hbue.ordering.notification.service.ChatAccessService;
import com.hbue.ordering.notification.service.ChatService;
import com.hbue.ordering.notification.service.NotificationPreferenceService;
import com.hbue.ordering.notification.vo.ChatConversationVO;
import com.hbue.ordering.notification.vo.ChatMessageVO;
import com.hbue.ordering.notification.vo.ChatPageVO;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * 订单聊天业务实现。负责会话创建、消息幂等、会话内序号、阅读水位和事务事件；所有用户身份来自认证结果。
 * 消息、会话摘要和outbox在同一个本地事务内提交，WebSocket成功不等于对方已读。
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 */
@Service
public class ChatServiceImpl extends ServiceImpl<ChatConversationMapper, ChatConversationDO> implements ChatService {

    /**
     * AI 助手会话类型。会话没有订单，靠类型与归属顾客区分。
     */
    private static final String CONVERSATION_TYPE_AI = "AI";

    /**
     * AI 消息的发送方来源标记。发送人仍是发起对话的顾客，来源标记用于前端区分。
     */
    private static final String SENDER_SIDE_AI = "AI";

    /**
     * 用户提问正文的最大字符数，与既有用户消息的 500 字限制一致。
     */
    private static final int USER_CONTENT_MAX_CHARS = 500;

    /**
     * 模型回答正文的最大字符数，与 chat_messages.content 列宽一致，超出部分截断。
     */
    private static final int AI_CONTENT_MAX_CHARS = 2000;

    private final ChatConversationMapper conversations;
    private final ChatMessageMapper messages;
    private final ChatOutboxMapper outbox;
    private final ChatAccessService access;
    private final RedisOperationsService redis;
    private final NotificationPreferenceService preferences;

    /**
     * 注入会话、消息和事件Mapper、授权服务、公共Redis组件及通知偏好；
     * 由Spring事务代理统一保护发送与创建操作。
     */
    public ChatServiceImpl(ChatConversationMapper c, ChatMessageMapper m, ChatOutboxMapper o, ChatAccessService a,
                           RedisOperationsService r, NotificationPreferenceService preferences) {
        conversations = c;
        messages = m;
        outbox = o;
        access = a;
        redis = r;
        this.preferences = preferences;
    }

    /**
     * 校验公开标识为规范UUID v4。先拒绝空值和错误格式，避免把任意客户端字符串当作可信资源标识。
     */
    private void uuid(String id) {
        if (id == null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"))
            bad("会话或消息标识不正确");
    }

    /**
     * 将输入校验失败转换为项目统一业务异常，交由HTTP或WebSocket边界输出安全提示。
     */
    private void bad(String text) {
        throw new BusinessException(CommonErrorCode.BAD_REQUEST, text);
    }

    /**
     * 读取会话并再次核验当前用户权限。Mapper查到数据不表示用户有权查看，必须经过角色及订单归属检查。
     */
    private ChatConversationDO require(long uid, String uuid) {
        uuid(uuid);
        var row = conversations.find(uuid);
        if (row == null) throw new BusinessException(CommonErrorCode.NOT_FOUND, "会话不存在");
        if (isAiConversation(row)) {
            // AI 助手会话没有订单，授权只看会话归属顾客，避免按订单上下文判权。
            if (row.getCustomerId() != uid) throw new BusinessException(CommonErrorCode.FORBIDDEN, "无权访问该会话");
            return row;
        }
        access.check(access.actor(uid), access.order(row.getOrderId()));
        return row;
    }

    /**
     * 将内部会话映射成公开摘要，并查询当前用户阅读水位之后的对方消息数；不把自己的发送计入未读。
     *
     * <p>关闭「商家聊天提醒」时未读数按 0 返回：会话和消息仍然保留、仍可正常收发，
     * 只是不显示红点；阅读水位继续独立维护，重新开启后未读会按真实水位恢复。</p>
     *
     * @param uid                当前认证用户内部编号
     * @param c                  会话记录
     * @param canSend            当前订单是否仍允许发送
     * @param receipt            是否查询对方阅读水位
     * @param chatReminderEnabled 当前用户是否开启聊天提醒，由调用方按请求查询一次后传入
     * @return 对外会话摘要
     */
    private ChatConversationVO view(long uid, ChatConversationDO c, boolean canSend, boolean receipt,
                                    boolean chatReminderEnabled) {
        return new ChatConversationVO(c.getConversationUuid(), c.getOrderId() == null ? 0L : c.getOrderId(),
                c.getOrderNo(), c.getWindowName(), c.getLastContent(),
                c.getLastMessageAt() == null ? c.getCreatedAt() : c.getLastMessageAt(), c.getLastSeq(),
                chatReminderEnabled ? messages.unread(c.getId(), uid) : 0, canSend,
                // 列表不额外查对方阅读水位；详情随已有chat.changed补查更新，无需逐消息查数据库。
                receipt ? messages.peerReadSeq(c.getId(), c.getCustomerId(), uid == c.getCustomerId()) : null,
                c.getConversationType() == null ? "ORDER" : c.getConversationType());
    }

    /**
     * 在当前业务事务内写入轻量outbox。此处不直接推Socket，防止事务回滚后客户端收到不存在的消息。
     */
    private void event(String uuid) {
        var e = new ChatOutboxDO();
        e.setEventUuid(UUID.randomUUID().toString());
        e.setConversationUuid(uuid);
        e.setAttempts(0L);
        outbox.insert(e);
    }

    /**
     * 显式点击联系商家后获取或创建会话。先验证真实订单与用户归属，再依赖订单唯一索引解决并发；支付本身不触发创建。
     */
    @Transactional
    public ChatConversationVO open(long uid, long orderId) {
        if (orderId <= 0) bad("订单编号不正确");
        var actor = access.actor(uid);
        var order = access.order(orderId);
        access.check(actor, order);
        // 偏好只影响未读展示，不影响会话创建与消息收发；每个请求最多查询一次。
        boolean chatReminderEnabled = preferences.isEnabled(uid, NotificationCategory.CHAT);
        // 支付后仍不预建；只有此显式入口执行，重复点击优先返回原会话。
        var old = conversations.byOrder(orderId);
        if (old != null) return view(uid, old, access.canSend(order), false, chatReminderEnabled);
        if (!actor.customer()) throw new BusinessException(CommonErrorCode.FORBIDDEN, "请等待顾客发起会话");
        if (!access.canSend(order)) throw new BusinessException(CommonErrorCode.CONFLICT, "该订单暂不支持发起沟通");
        var c = new ChatConversationDO();
        c.setConversationUuid(UUID.randomUUID().toString());
        c.setOrderId(orderId);
        c.setOrderNo(order.orderNo());
        c.setCustomerId(order.customerId());
        c.setWindowId(order.windowId());
        c.setWindowName(order.windowName() == null ? "店铺" : order.windowName());
        // 并发插入由订单唯一键 uk_chat_order 兜底，随后必须当前读，不能沿用之前的快照。
        // 前置条件：chat_conversations 不得存在 (conversation_type, customer_id) 这种覆盖 ORDER 会话的唯一索引，
        // 否则顾客已有其它订单会话时插入会静默冲突（ON DUPLICATE KEY UPDATE order_id=order_id 只改旧行），
        // 随后按本订单当前读查不到行（详见迁移 V16__scope_chat_unique_to_ai.sql）。
        conversations.create(c);
        var saved = conversations.byOrderCurrent(orderId);
        if (saved == null) {
            // 正常路径下 uk_chat_order 必能读到本订单会话；为空说明命中了非订单键的意外冲突，
            // 按业务冲突（409）返回，不能把空指针以系统内部异常（500）暴露给前端。
            throw new BusinessException(CommonErrorCode.CONFLICT, "会话创建冲突，请稍后重试");
        }
        event(saved.getConversationUuid());
        return view(uid, saved, true, false, chatReminderEnabled);
    }

    /**
     * 读取授权会话及当前可发送状态。历史只读与是否能继续发送分别判断，订单完成不删除已有聊天。
     */
    public ChatConversationVO detail(long uid, String uuid) {
        var c = require(uid, uuid);
        // AI 助手会话的消息由 AI 服务投递，用户不能直接往里发消息。
        boolean canSend = isAiConversation(c) ? false : access.canSend(access.order(c.getOrderId()));
        return view(uid, c, canSend, true,
                preferences.isEnabled(uid, NotificationCategory.CHAT));
    }

    /**
     * 按当前用户可访问范围查询游标页。游标属于其他用户时拒绝；额外取一条判断下一页，避免加载全部记录。
     */
    public ChatPageVO<ChatConversationVO> page(long uid, String cursor, int size) {
        if (size < 1 || size > 50) bad("每页数量应为1至50");
        if (cursor != null) require(uid, cursor);
        var actor = access.actor(uid);
        if (!actor.customer() && actor.windows().isEmpty()) return new ChatPageVO<>(List.of(), null, false);
        var rows = conversations.page(uid, actor.customer(), actor.windows(), cursor, size + 1);
        boolean more = rows.size() > size;
        // 分页映射前只查询一次偏好，避免每个会话重复访问偏好表。
        boolean chatReminderEnabled = preferences.isEnabled(uid, NotificationCategory.CHAT);
        var items = rows.stream().limit(size).map(c -> view(uid, c, false, false, chatReminderEnabled)).toList();
        return new ChatPageVO<>(items, more ? items.getLast().conversationUuid() : null, more);
    }

    /**
     * 按seq查询历史或断线后的增量。before和after互斥；首屏倒序取最近消息，增量按升序避免跳过中间缺口。
     */
    public ChatPageVO<ChatMessageVO> messages(long uid, String uuid, Long before, Long after, int size) {
        if (size < 1 || size > 50 || (before != null && before <= 0) || (after != null && after < 0) || (before != null && after != null))
            bad("消息分页参数不正确");
        var c = require(uid, uuid);
        var rows = messages.page(c.getId(), before, after, size + 1);
        boolean more = rows.size() > size;
        var items = rows.stream().limit(size).map(ChatMessageVO::from).toList();
        return new ChatPageVO<>(items, more ? Long.toString(items.getLast().seq()) : null, more);
    }

    /**
     * 在会话行锁保护下发送纯文字。先检查已提交的幂等记录，再检查可发送期限和账号限流；重复重试不再次扣配额或增加seq。
     */
    @Transactional
    public ChatMessageVO send(long uid, ChatSendRequest cmd) {
        if (cmd == null) bad("消息不能为空");
        uuid(cmd.conversationUuid());
        uuid(cmd.clientMessageId());
        String content = cmd.content();
        if (content == null || content.isBlank() || content.codePointCount(0, content.length()) > 500)
            bad("请输入1至500字的消息");
        var actor = access.actor(uid);
        var c = conversations.lock(cmd.conversationUuid());
        if (c == null) throw new BusinessException(CommonErrorCode.NOT_FOUND, "会话不存在");
        // AI 助手会话只接受 AI 服务投递的消息，用户直接发送会绕过模型与配额控制。
        if (isAiConversation(c)) throw new BusinessException(CommonErrorCode.CONFLICT, "AI 助手会话不支持直接发送消息");
        var order = access.order(c.getOrderId());
        access.check(actor, order);
        // 先查幂等再查期限：已成功但ACK丢失的重试，不应因为刚过24小时而丢失原结果。
        var old = messages.duplicate(c.getId(), uid, cmd.clientMessageId());
        if (old != null) {
            if (!old.getContent().equals(content))
                throw new BusinessException(CommonErrorCode.CONFLICT, "重试消息内容不能更改");
            return ChatMessageVO.from(old);
        }
        if (!access.canSend(order))
            throw new BusinessException(CommonErrorCode.CONFLICT, "沟通期限已结束，当前会话只读");
        // 账号限流覆盖全部设备连接，计数和TTL通过公共Redis组件原子维护。
        try {
            Long second = redis.increment("chat:send:second:" + uid, Duration.ofSeconds(1));
            Long minute = redis.increment("chat:send:minute:" + uid, Duration.ofMinutes(1));
            if (second == null || minute == null) throw new IllegalStateException();
            if (second > 2 || minute > 30)
                throw new BusinessException(CommonErrorCode.TOO_MANY_REQUESTS, "发送太快，请稍后再试");
        } catch (BusinessException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "暂时无法发送，请稍后重试");
        }
        var m = new ChatMessageDO();
        m.setMessageUuid(UUID.randomUUID().toString());
        m.setConversationId(c.getId());
        m.setSeq(c.getLastSeq() + 1);
        m.setSenderId(uid);
        m.setSenderUuid(actor.uuid());
        m.setSenderName(actor.name());
        m.setSenderSide(actor.customer() ? "CUSTOMER" : "MERCHANT");
        m.setClientMessageId(cmd.clientMessageId());
        m.setContent(content);
        m.setCreatedAt(java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai")));
        // 三次写入同属本地事务，任意失败都回滚，推送任务看不到未提交消息。
        messages.insert(m);
        conversations.advance(c.getId(), m.getSeq(), content);
        event(c.getConversationUuid());
        return ChatMessageVO.from(m);
    }

    /**
     * 提交本人实际阅读位置。水位不能超过已提交最大序号，SQL用GREATEST保证并发请求不会把已读位置回退。
     */
    @Transactional
    public void read(long uid, String uuid, long seq) {
        var c = require(uid, uuid);
        if (seq < 0 || seq > c.getLastSeq()) bad("已读位置不正确");
        messages.read(c.getId(), uid, seq);
        event(uuid);
    }

    /**
     * 查询本人当前可见会话的未读总量。店主无直接窗口授权时返回零，不把平台或餐厅范围展开成私人会话。
     *
     * <p>关闭「商家聊天提醒」后返回零：聊天仍可实时收发，只是不参与角标汇总；
     * 未读水位不会被修改，重新开启后按真实未读恢复。</p>
     */
    public long unread(long uid) {
        if (!preferences.isEnabled(uid, NotificationCategory.CHAT)) return 0;
        var a = access.actor(uid);
        return !a.customer() && a.windows().isEmpty() ? 0 : conversations.unreadTotal(uid, a.customer(), a.windows());
    }

    /**
     * 批量筛选在线推送接收者。
     *
     * <p>先查一次会话、再查一次订单上下文，之后按用户判权：顾客只需比对订单顾客编号，不产生远程调用；
     * 店主才回源角色与直接窗口。任一步失败都不推送该用户，不向在线连接泄露会话信息。</p>
     */
    public java.util.Set<Long> readableUsers(String uuid, java.util.Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) return java.util.Set.of();
        try {
            var row = conversations.find(uuid);
            if (row == null) return java.util.Set.of();
            if (isAiConversation(row)) {
                // AI 助手会话只有归属顾客一个接收者，不涉及商家侧推送。
                var aiAllowed = new java.util.HashSet<Long>();
                for (Long uid : userIds) {
                    if (uid != null && uid.equals(row.getCustomerId())) aiAllowed.add(uid);
                }
                return aiAllowed;
            }
            var order = access.order(row.getOrderId());
            if (order == null) return java.util.Set.of();
            var allowed = new java.util.HashSet<Long>();
            for (Long uid : userIds) {
                if (uid == null) continue;
                // 顾客归属只比对订单事实，命中即授权，无需再查用户服务。
                if (uid.equals(order.customerId())) {
                    allowed.add(uid);
                    continue;
                }
                try {
                    var actor = access.actor(uid);
                    if ("STALL_MANAGER".equals(actor.role()) && actor.windows().contains(order.windowId()))
                        allowed.add(uid);
                } catch (RuntimeException ignored) {
                    // 单个接收者授权失败只跳过本人，不影响同一事件的其他连接。
                }
            }
            return allowed;
        } catch (RuntimeException e) {
            // 会话或订单事实不可用时整条事件都不推送，保持与逐条校验一致的 fail-closed。
            return java.util.Set.of();
        }
    }

    /**
     * 与发送共用会话锁，撤回标记、摘要和Outbox同事务提交，失败全部回滚。
     */
    @Transactional
    public ChatMessageVO revoke(long uid, String conversationUuid, String messageUuid) {
        uuid(conversationUuid);
        uuid(messageUuid);
        var c = conversations.lock(conversationUuid);
        if (c == null) throw new BusinessException(CommonErrorCode.NOT_FOUND, "会话不存在");
        access.check(access.actor(uid), access.order(c.getOrderId()));
        var m = messages.findMessage(c.getId(), messageUuid);
        if (m == null || m.getSenderId() != uid)
            throw new BusinessException(CommonErrorCode.FORBIDDEN, "只能撤回本人消息");
        // 重复请求不产生重复事件，VO始终屏蔽原文，发送重试仍可核验幂等内容。
        if (m.getRevokedAt() != null) return ChatMessageVO.from(m);
        var now = java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai"));
        if (messages.revoke(m.getId(), uid, now) != 1)
            throw new BusinessException(CommonErrorCode.CONFLICT, "消息已超过十分钟，无法撤回");
        m.setRevokedAt(now);
        conversations.revokePreview(c.getId(), m.getSeq());
        event(conversationUuid);
        return ChatMessageVO.from(m);
    }

    /**
     * 按已加载UUID补查，避免只刷新最近一页而漏掉较早历史的撤回变化。
     */
    public List<ChatMessageVO> revoked(long uid, String conversationUuid, List<String> ids) {
        var c = require(uid, conversationUuid);
        if (ids == null || ids.size() > 50) bad("每次最多查询50条消息");
        for (String id : ids) uuid(id);
        if (ids.isEmpty()) return List.of();
        return messages.revoked(c.getId(), ids).stream().map(ChatMessageVO::from).toList();
    }

    /**
     * 创建或获取该用户的 AI 助手会话。
     *
     * <p>AI 会话没有订单，靠会话类型与归属顾客识别；同一顾客只保留一个 AI 会话，
     * 由 (conversation_type, customer_id) 唯一索引兜底并发。返回的会话公开标识同时
     * 是 AI 侧的会话标识，两侧据此关联模型上下文与展示消息。</p>
     *
     * @param customerId       归属顾客内部编号
     * @param conversationUuid 期望的会话公开标识，由 AI 服务生成
     * @return 会话公开标识
     */
    @Transactional
    public String openAiConversation(long customerId, String conversationUuid) {
        uuid(conversationUuid);
        var actor = access.actor(customerId);
        if (!actor.customer()) throw new BusinessException(CommonErrorCode.FORBIDDEN, "AI 助手会话仅面向学生用户");
        var existing = conversations.find(conversationUuid);
        if (existing != null) {
            // 标识已被占用：只有归属本人的 AI 会话可以复用，其余一律拒绝。
            if (!isAiConversation(existing) || existing.getCustomerId() != customerId)
                throw new BusinessException(CommonErrorCode.FORBIDDEN, "会话标识已被占用");
            return existing.getConversationUuid();
        }
        var mine = conversations.byTypeCustomer(CONVERSATION_TYPE_AI, customerId);
        if (mine != null) return mine.getConversationUuid();
        var row = new ChatConversationDO();
        row.setConversationUuid(conversationUuid);
        row.setConversationType(CONVERSATION_TYPE_AI);
        row.setCustomerId(customerId);
        row.setWindowName("AI 助手");
        row.setLastSeq(0L);
        row.setLastContent("");
        row.setCreatedAt(java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai")));
        try {
            conversations.insert(row);
        } catch (org.springframework.dao.DuplicateKeyException conflict) {
            // 并发创建：唯一索引已挡住重复，改为复用已存在的会话。
            var concurrent = conversations.byTypeCustomer(CONVERSATION_TYPE_AI, customerId);
            if (concurrent != null) return concurrent.getConversationUuid();
            throw conflict;
        }
        return row.getConversationUuid();
    }

    /**
     * 写入一轮 AI 对话：用户提问与模型回答成对落库。
     *
     * <p>由 AI 服务的投递任务调用。幂等键是两条消息各自的公开标识，重复投递只补齐
     * 缺失的那条，不重复占用会话序号。消息、会话摘要与推送事件在同一事务内提交，
     * 事务失败整体回滚，不会出现「消息已入库但推送事件丢失」。</p>
     *
     * <p>模型回答的发送方归属该顾客但来源标记为 AI：顾客是提问者，回答不需要计入
     * 本人未读，未读统计仍按对方消息口径计算。</p>
     *
     * @param customerId 归属顾客内部编号
     * @param request    本轮内容与元数据
     */
    @Transactional
    public void appendAiTurn(long customerId, AiChatTurnRequest request) {
        if (request == null) bad("请求不能为空");
        uuid(request.conversationUuid());
        uuid(request.userMessageUuid());
        uuid(request.messageUuid());
        var c = conversations.lock(request.conversationUuid());
        if (c == null) throw new BusinessException(CommonErrorCode.NOT_FOUND, "会话不存在");
        if (!isAiConversation(c) || c.getCustomerId() != customerId)
            throw new BusinessException(CommonErrorCode.FORBIDDEN, "会话不属于当前用户");
        var actor = access.actor(customerId);
        var now = java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai"));
        long seq = c.getLastSeq();

        // 用户提问：与既有用户消息同源，发送方是顾客本人。
        if (messages.duplicate(c.getId(), customerId, request.userMessageUuid()) == null) {
            var user = new ChatMessageDO();
            user.setMessageUuid(request.userMessageUuid());
            user.setConversationId(c.getId());
            user.setSeq(seq + 1);
            user.setSenderId(customerId);
            user.setSenderUuid(actor.uuid());
            user.setSenderName(actor.name());
            user.setSenderSide("CUSTOMER");
            user.setClientMessageId(request.userMessageUuid());
            user.setContent(limitContent(request.userMessage(), USER_CONTENT_MAX_CHARS));
            user.setCreatedAt(now);
            messages.insert(user);
            seq = user.getSeq();
            conversations.advance(c.getId(), seq, user.getContent());
        }

        // 模型回答：写入回答正文与来源元数据，供前端展示与成本排查。
        if (messages.duplicate(c.getId(), customerId, request.messageUuid()) == null) {
            var answer = new ChatMessageDO();
            answer.setMessageUuid(request.messageUuid());
            answer.setConversationId(c.getId());
            answer.setSeq(seq + 1);
            answer.setSenderId(customerId);
            answer.setSenderUuid(actor.uuid());
            answer.setSenderName("AI 助手");
            answer.setSenderSide(SENDER_SIDE_AI);
            answer.setClientMessageId(request.messageUuid());
            answer.setContent(limitContent(request.assistantMessage(), AI_CONTENT_MAX_CHARS));
            answer.setAiScene(request.aiScene());
            answer.setAiModel(request.aiModel());
            answer.setAiInputTokens(request.inputTokens());
            answer.setAiOutputTokens(request.outputTokens());
            answer.setAiToolTrace(request.aiToolTrace());
            answer.setCreatedAt(now);
            messages.insert(answer);
            conversations.advance(c.getId(), answer.getSeq(), answer.getContent());
        }

        event(c.getConversationUuid());
    }

    /**
     * 清空某顾客在通知侧的 AI 展示会话与消息。
     *
     * <p>先锁会话行再删除，与 AI 投递写入互斥；会话不存在时直接返回 0，保证重复调用幂等。</p>
     *
     * @param customerId 归属顾客内部编号
     * @return 删除的会话数量
     */
    @Transactional
    public int clearAiHistory(long customerId) {
        var c = conversations.byTypeCustomer(CONVERSATION_TYPE_AI, customerId);
        if (c == null) {
            return 0;
        }
        var locked = conversations.lock(c.getConversationUuid());
        if (locked == null) {
            return 0;
        }
        return deleteAiConversation(locked);
    }

    /**
     * 分批清理超过留存期的 AI 会话，不影响订单聊天。
     *
     * <p>只按 AI 会话最近消息时间判断过期；每批限制数量，避免单轮持有过多行锁。</p>
     *
     * @param cutoff 留存截止时间
     * @param limit  单批上限
     * @return 清理的会话数量
     */
    @Transactional
    public int purgeExpiredAiHistory(java.time.LocalDateTime cutoff, int limit) {
        if (cutoff == null || limit <= 0) {
            return 0;
        }
        var expired = conversations.expiredAi(cutoff, limit);
        int removed = 0;
        for (ChatConversationDO row : expired) {
            if (row == null) {
                continue;
            }
            var locked = conversations.lock(row.getConversationUuid());
            if (locked != null) {
                removed += deleteAiConversation(locked);
            }
        }
        return removed;
    }

    /**
     * 删除一个 AI 会话及其消息、阅读水位、待投递事件与会话行。
     *
     * @param conversation 已加锁的 AI 会话
     * @return 删除的会话数量（1）
     */
    private int deleteAiConversation(ChatConversationDO conversation) {
        messages.deleteByConversation(conversation.getId());
        messages.deleteReadState(conversation.getId());
        outbox.deleteByConversationUuid(conversation.getConversationUuid());
        conversations.deleteById(conversation.getId());
        return 1;
    }

    /**
     * 判断是否为 AI 助手会话。
     *
     * @param row 会话记录
     * @return 是 AI 会话返回 true
     */
    private boolean isAiConversation(ChatConversationDO row) {
        return CONVERSATION_TYPE_AI.equals(row.getConversationType());
    }

    /**
     * 按码点截断正文到列宽上限，避免超长内容导致插入失败。
     *
     * @param text     原文
     * @param maxChars 最大字符数
     * @return 截断后的正文
     */
    private String limitContent(String text, int maxChars) {
        if (text == null) return "";
        int chars = text.codePointCount(0, text.length());
        if (chars <= maxChars) return text;
        return text.substring(0, text.offsetByCodePoints(0, maxChars));
    }
}
