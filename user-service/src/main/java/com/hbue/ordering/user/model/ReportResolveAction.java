package com.hbue.ordering.user.model;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;

/**
 * 举报处置动作。
 *
 * <p>与「更新举报状态」区分开：状态只是队列标记，动作会真的改动被举报内容
 * （隐藏评论、重置头像、重置昵称）。请求不携带动作时只更新状态。</p>
 *
 * <p>动作与角色严格绑定（2026-12-30 决策 D3）：</p>
 * <ul>
 *   <li>{@link #HIDE_COMMENT}：隐藏评论。系统管理员、总经理、食堂经理可用，
 *       食堂经理只能处理来源属于本餐厅的评论；</li>
 *   <li>{@link #RESET_AVATAR}、{@link #RESET_NICKNAME}：重置违规头像与昵称。
 *       头像、昵称属于账号级内容，处置权只在系统管理员，不向经理开放。</li>
 * </ul>
 *
 * @author order-system
 * @date 2026-12-30
 */
public enum ReportResolveAction {

    /**
     * 隐藏被举报的评论或讨论。
     */
    HIDE_COMMENT("隐藏评论"),

    /**
     * 重置被举报账号的头像（封内容 + 删文件 + 清列）。
     */
    RESET_AVATAR("重置头像"),

    /**
     * 重置被举报账号的昵称（改名 + 收黑名单 + 踢下线）。
     */
    RESET_NICKNAME("重置昵称");

    /**
     * 动作中文名，用于审计与提示。
     */
    private final String label;

    ReportResolveAction(String label) {
        this.label = label;
    }

    /**
     * 获取动作中文名。
     *
     * @return 中文名
     */
    public String label() {
        return label;
    }

    /**
     * 解析外部传入的处置动作。
     *
     * <p>空值表示本次只更新状态，不执行内容处置；未知动作直接拒绝，
     * 不做静默忽略，避免管理端点了按钮却什么也没发生。</p>
     *
     * @param value 外部动作字符串
     * @return 动作枚举；未携带动作时返回 null
     */
    public static ReportResolveAction parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        for (ReportResolveAction action : values()) {
            if (action.name().equalsIgnoreCase(value.trim())) {
                return action;
            }
        }
        throw new BusinessException(CommonErrorCode.BAD_REQUEST, "不支持的处置动作：" + value);
    }
}
