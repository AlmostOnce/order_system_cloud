package com.hbue.ordering.user.model;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;

/**
 * 举报对象类型。
 *
 * <p>评论由 comment-service 持有，头像与昵称由 user-service 持有；
 * 举报表只保存公开标识（评论 ID 或用户 UUID），不跨服务持有业务正文，
 * 避免内容被处置后举报队列还留着敏感副本。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
public enum ReportTargetType {
    COMMENT("评论"),
    AVATAR("头像"),
    NICKNAME("昵称");

    private final String label;

    ReportTargetType(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /**
     * 严格解析外部传入的枚举值；未知类型直接拒绝，避免落进 "OTHER" 掩盖接口误用。
     *
     * @param value 外部枚举字符串
     * @return 枚举
     */
    public static ReportTargetType from(String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "举报对象类型不能为空");
        }
        for (ReportTargetType type : values()) {
            if (type.name().equalsIgnoreCase(value.trim())) {
                return type;
            }
        }
        throw new BusinessException(CommonErrorCode.BAD_REQUEST, "举报对象类型不合法：" + value);
    }
}
