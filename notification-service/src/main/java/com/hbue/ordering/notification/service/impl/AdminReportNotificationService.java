package com.hbue.ordering.notification.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.notification.dto.AdminReportNotificationRequest;
import com.hbue.ordering.notification.dto.NotificationDraft;
import com.hbue.ordering.notification.model.NotificationCategory;
import com.hbue.ordering.notification.service.SystemNotificationWriter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

/**
 * 举报受理站内信落库服务。
 *
 * <p>每次有效举报由用户服务为每个启用系统管理员调用一次，分类固定为 SYSTEM，
 * 不受偏好控制、不可关闭。消息标题直接带举报类型，正文带累计次数与内容摘要，
 * 管理员不用点开受理页就能判断紧急程度，完整内容仍以举报受理页快照为准。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Service
public class AdminReportNotificationService {

    /** 通知类型编码，长度不超过通知表 32 字符上限。 */
    private static final String TYPE = "CONTENT_REPORT";

    /** 消息中心跳转业务类型。 */
    private static final String BIZ_TYPE = "CONTENT_REPORT";

    /** 类型中文名；未知类型保留原文，避免内部调用升级后消息变成空白。 */
    private static final Map<String, String> REPORT_LABELS = Map.of(
            "SPAM", "垃圾灌水",
            "ABUSE", "人身攻击",
            "OBSCENE", "色情低俗",
            "ADVERTISING", "引流广告",
            "OTHER", "其他违规"
    );

    /** 对象中文名；与举报对象类型枚举保持一致。 */
    private static final Map<String, String> TARGET_LABELS = Map.of(
            "COMMENT", "评论",
            "AVATAR", "头像",
            "NICKNAME", "昵称"
    );

    private final SystemNotificationWriter writer;

    public AdminReportNotificationService(SystemNotificationWriter writer) {
        this.writer = writer;
    }

    /**
     * 幂等写入一条举报通知。
     *
     * @param request 内部请求
     */
    @Transactional
    public void send(AdminReportNotificationRequest request) {
        if (request == null || request.recipientId() == null || request.recipientId() <= 0) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "举报通知接收人无效");
        }
        if (request.eventId() == null || request.eventId().isBlank()) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "举报通知事件标识不能为空");
        }

        String typeLabel = REPORT_LABELS.getOrDefault(request.reportType(), request.reportType());
        String targetLabel = TARGET_LABELS.getOrDefault(request.targetType(), request.targetType());
        String snapshot = request.targetContent() == null ? "" : request.targetContent().trim();
        if (snapshot.length() > 80) {
            snapshot = snapshot.substring(0, 80) + "…";
        }
        String title = "新举报：" + typeLabel;
        String content = "收到一条针对" + targetLabel + "的举报，类型：" + typeLabel
                + "；内容：" + (snapshot.isEmpty() ? "（无快照）" : snapshot)
                + "；该对象累计被举报 " + request.reportCount() + " 次。请到「举报受理」页处理。";

        writer.write(new NotificationDraft(
                request.recipientId(),
                request.eventId(),
                TYPE,
                title,
                content,
                "平台举报通知",
                "收到一条新的内容举报，请到「举报受理」页处理。",
                BIZ_TYPE,
                request.targetType() + ":" + request.targetId(),
                NotificationCategory.SYSTEM
        ));
    }
}
