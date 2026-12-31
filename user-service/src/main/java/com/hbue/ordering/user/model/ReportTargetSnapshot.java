package com.hbue.ordering.user.model;

import lombok.Data;

/**
 * 某个被举报对象的最新一条举报快照。
 *
 * <p>受理处置前用它确认三件事：这个对象最近一次举报是哪条（用于生成处置来源）、
 * 被举报内容的作者是谁（头像、昵称处置需要）、来源档口与餐厅是哪个
 * （食堂经理的数据范围校验需要）。</p>
 *
 * <p>同一对象的多次举报共用一个队列状态，但来源归属可能不同
 * （历史数据可能为空），因此取最新一条作为当前判定依据。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Data
public class ReportTargetSnapshot {

    /**
     * 最新一条举报记录 ID，用于生成 {@code REPORT:<id>} 处置来源。
     */
    private Long reportId;

    /**
     * 被举报内容作者的对外标识；未定位时为空，重置类动作因此无法执行。
     */
    private String targetUserUuid;

    /**
     * 来源讨论所属档口 ID；反查失败或非评论类举报时为空。
     */
    private Long sourceWindowId;

    /**
     * 来源档口所属餐厅 ID；反查失败或非评论类举报时为空。
     */
    private Long sourceRestaurantId;
}
