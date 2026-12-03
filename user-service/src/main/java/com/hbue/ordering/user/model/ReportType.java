package com.hbue.ordering.user.model;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;

/**
 * 举报类型。
 *
 * <p>消息文案按该枚举生成：管理员收到的系统消息标题直接告诉他是哪一类举报，
 * 不需要点进站内信再猜。类型名入库保持稳定，展示名可独立调整。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
public enum ReportType {
    SPAM("垃圾灌水"),
    ABUSE("人身攻击"),
    OBSCENE("色情低俗"),
    ADVERTISING("引流广告"),
    OTHER("其他违规");

    private final String label;

    ReportType(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /**
     * 严格解析外部传入的枚举值。
     *
     * @param value 外部枚举字符串
     * @return 枚举
     */
    public static ReportType from(String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "举报类型不能为空");
        }
        for (ReportType type : values()) {
            if (type.name().equalsIgnoreCase(value.trim())) {
                return type;
            }
        }
        throw new BusinessException(CommonErrorCode.BAD_REQUEST, "举报类型不合法：" + value);
    }
}
