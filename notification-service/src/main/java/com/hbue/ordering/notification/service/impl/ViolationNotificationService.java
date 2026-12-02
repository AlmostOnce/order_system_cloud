package com.hbue.ordering.notification.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.notification.dto.NotificationDraft;
import com.hbue.ordering.notification.dto.ViolationWarningNotificationRequest;
import com.hbue.ordering.notification.model.NotificationCategory;
import com.hbue.ordering.notification.service.SystemNotificationWriter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 平台治理警告站内信落库服务（违规处置方案 §3.2/§7）。
 *
 * <p>由用户服务处罚升级制在首违警告时调用：告知违规者"内容已被重置、再犯的后果"。
 * 与其它系统通知共用统一写入器的长度截断、幂等落库与实时推送；分类固定为
 * {@code SYSTEM}——治理消息不受用户偏好控制，也不能被关闭。</p>
 *
 * <p>同一前科记录的重试由接收人与事件标识的唯一约束吸收，不会重复警告。</p>
 *
 * @author order-system
 * @date 2026-12-02
 */
@Service
public class ViolationNotificationService {

    /**
     * 治理警告通知类型编码，客户端可按此类型展示图标；不超过通知表 32 字符上限。
     */
    private static final String VIOLATION_WARNING_TYPE = "VIOLATION_WARNING";

    /**
     * 标题兜底文案。
     */
    private static final String DEFAULT_TITLE = "平台治理通知";

    /**
     * 正文兜底文案。
     */
    private static final String DEFAULT_CONTENT = "您的账号存在违规内容，已被平台处置，请遵守社区规范。";

    /**
     * 站内信统一写入器。
     */
    private final SystemNotificationWriter writer;

    /**
     * 创建治理警告通知服务。
     *
     * @param writer 站内信统一写入器
     */
    public ViolationNotificationService(SystemNotificationWriter writer) {
        this.writer = writer;
    }

    /**
     * 幂等写入治理警告站内信。
     *
     * <p>参数来自可信内部调用，仍由写入器做长度与空值防御；事件标识缺失或
     * 接收人非法直接拒绝，避免产生无法追溯的通知记录。</p>
     *
     * @param request 内部请求
     */
    @Transactional
    public void sendViolationWarning(ViolationWarningNotificationRequest request) {
        if (request == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "通知请求不能为空");
        }
        writer.write(new NotificationDraft(request.recipientId(), request.eventId(), VIOLATION_WARNING_TYPE,
                request.title(), request.content(), DEFAULT_TITLE, DEFAULT_CONTENT,
                "SYSTEM", null, NotificationCategory.SYSTEM));
    }
}
