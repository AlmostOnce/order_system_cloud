package com.hbue.ordering.user.model;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 收藏事件发件箱导出查询的投影行。
 *
 * <p>只用于受内部令牌保护的历史回填导出，字段与发件箱表一一对应，
 * 不额外拼接用户资料或账号信息。</p>
 */
@Data
public class FavoriteEventExportRow {
    /**
     * 发件箱自增主键，同时作为分页游标与事件数值版本来源。
     */
    private Long id;
    /**
     * 用户库内部用户编号，仅供通过内部凭据验证的服务消费。
     */
    private Long userId;
    /**
     * 收藏目标类型：PRODUCT 菜品或 WINDOW 店铺。
     */
    private String targetType;
    /**
     * 商品服务中的菜品或窗口编号。
     */
    private Long targetId;
    /**
     * 本次事件动作：true 收藏、false 取消（取消墓碑）。
     */
    private Boolean active;
    /**
     * 用户库事务登记的业务变更时间，回填按该时间归属统计周期。
     */
    private LocalDateTime changedAt;
}
