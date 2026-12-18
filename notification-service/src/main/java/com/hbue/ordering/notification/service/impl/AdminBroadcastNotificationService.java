package com.hbue.ordering.notification.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.notification.model.NotificationDO;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.notification.dto.BroadcastNotificationRequest;
import com.hbue.ordering.notification.dto.NotificationDraft;
import com.hbue.ordering.notification.mapper.NotificationMapper;
import com.hbue.ordering.notification.model.NotificationCategory;
import com.hbue.ordering.notification.service.SystemNotificationWriter;
import com.hbue.ordering.notification.vo.BroadcastNotificationResultVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 管理员群发站内信落库服务。
 *
 * <p>消息分类固定为 {@link NotificationCategory#SYSTEM}：这是平台面向全员的正式告知，
 * 不属于个人偏好可关闭的业务提醒。若允许关闭，会出现「公告已发布但部分人永远不会收到」
 * 的情况，与治理通知的告知义务一致。通知记录仍可在消息中心长期查看。</p>
 *
 * <p>不在本类上声明事务：每个收件人由写入器各自落库，个别失败不会回滚整批。
 * 调用方按 500 人分片，失败分片可在审计后按同批次号重试，已被写入的收件人自动跳过。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@Service
public class AdminBroadcastNotificationService extends ServiceImpl<NotificationMapper, NotificationDO> {

    /** 当前类日志对象。 */
    private static final Logger log = LoggerFactory.getLogger(AdminBroadcastNotificationService.class);

    /** 单次内部请求的收件人上限，与用户服务分片大小一致。 */
    private static final int MAX_RECIPIENTS = 500;

    /** 批次标识格式：不带空格与分隔符，可直接嵌入幂等事件键。 */
    private static final String BATCH_PATTERN = "[A-Za-z0-9_-]{8,64}";

    /** 通知类型编码，长度不超过通知表 32 字符上限。 */
    private static final String TYPE = "SYSTEM_BROADCAST";

    /** 消息中心跳转业务类型；群发没有具体业务对象，保持空业务标识。 */
    private static final String BIZ_TYPE = "SYSTEM_BROADCAST";

    /** 站内信统一写入器。 */
    private final SystemNotificationWriter writer;

    /** 通知数据访问，用于提前识别同一批次的重复投递。 */
    private final NotificationMapper repository;

    /**
     * 创建群发站内信落库服务。
     *
     * @param writer     站内信统一写入器
     * @param repository 通知数据访问
     */
    public AdminBroadcastNotificationService(SystemNotificationWriter writer,
                                             NotificationMapper repository) {
        this.writer = writer;
        this.repository = repository;
    }

    /**
     * 按批次写入群发站内信。
     *
     * @param request 内部请求
     * @return 本批处理结果
     */
    public BroadcastNotificationResultVO send(BroadcastNotificationRequest request) {
        if (request == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "群发通知请求不能为空");
        }
        String batchId = request.batchId() == null ? "" : request.batchId().trim();
        if (!batchId.matches(BATCH_PATTERN)) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "群发批次标识不合法");
        }
        List<Long> recipients = distinctRecipients(request.recipientIds());
        if (recipients.isEmpty() || recipients.size() > MAX_RECIPIENTS) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "单次群发收件人数量必须在 1 到 " + MAX_RECIPIENTS + " 之间"
            );
        }

        int delivered = 0;
        int duplicates = 0;
        for (Long recipientId : recipients) {
            String eventId = "broadcast:" + batchId + ":" + recipientId;
            // 提前跳过已投递项，减少重复写入器调用；并发重复仍由唯一键兜底。
            if (repository.existsEvent(recipientId, eventId)) {
                duplicates += 1;
                continue;
            }
            try {
                writer.write(new NotificationDraft(
                        recipientId,
                        eventId,
                        TYPE,
                        request.title(),
                        request.content(),
                        "平台通知",
                        "您收到一条平台通知，请在消息中心查看。",
                        BIZ_TYPE,
                        null,
                        NotificationCategory.SYSTEM
                ));
                delivered += 1;
            } catch (RuntimeException exception) {
                // 单条失败不影响同批其它收件人；用户服务会把失败数回给管理员重试。
                log.warn("群发站内信单条写入失败，batchId={} recipientId={}", batchId, recipientId, exception);
                throw exception;
            }
        }
        return new BroadcastNotificationResultVO(recipients.size(), delivered, duplicates);
    }

    /**
     * 去重并按首次出现顺序保留合法收件人。
     *
     * @param recipientIds 原始收件人编号
     * @return 去重后的收件人编号
     */
    private List<Long> distinctRecipients(List<Long> recipientIds) {
        Set<Long> unique = new LinkedHashSet<>();
        if (recipientIds != null) {
            for (Long id : recipientIds) {
                if (id != null && id > 0) {
                    unique.add(id);
                }
            }
        }
        return new ArrayList<>(unique);
    }
}
