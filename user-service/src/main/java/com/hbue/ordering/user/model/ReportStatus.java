package com.hbue.ordering.user.model;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;

/**
 * 举报队列状态。
 *
 * <p>同一对象的多次举报共用聚合状态：任何一条还在 PENDING，队列里就显示待受理；
 * 处置动作按对象整体更新，不逐条改状态，避免出现"同一条评论有的已处理有的待处理"。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
public enum ReportStatus {
    PENDING("待受理"),
    PROCESSING("处理中"),
    RESOLVED("已处置"),
    REJECTED("已驳回");

    private final String label;

    ReportStatus(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /**
     * 严格解析外部传入的状态。
     *
     * @param value 外部状态字符串
     * @return 枚举
     */
    public static ReportStatus from(String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "举报状态不能为空");
        }
        for (ReportStatus status : values()) {
            if (status.name().equalsIgnoreCase(value.trim())) {
                return status;
            }
        }
        throw new BusinessException(CommonErrorCode.BAD_REQUEST, "举报状态不合法：" + value);
    }
}
