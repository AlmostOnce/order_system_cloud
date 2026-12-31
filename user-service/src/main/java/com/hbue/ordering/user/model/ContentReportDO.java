package com.hbue.ordering.user.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 内容举报持久化对象（表 content_report）。
 *
 * <p>每次有效举报写一行，累计次数由聚合查询得到，不单独维护计数器——
 * 计数器与明细分表会出现不一致，且无法回答「谁在什么时候举报的」。
 * 唯一键 {@code (reporter_id, target_type, target_id)} 让同一人不能重复刷高次数。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Data
@TableName("content_report")
public class ContentReportDO {

    /** 举报记录 ID，同时作为通知事件标识的一部分。 */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 举报人内部用户 ID。 */
    @TableField("reporter_id")
    private Long reporterId;

    /** 举报对象类型：COMMENT 评论 / AVATAR 头像 / NICKNAME 昵称。 */
    @TableField("target_type")
    private String targetType;

    /** 对象公开标识，不存内部敏感主键。 */
    @TableField("target_id")
    private String targetId;

    /** 举报时的内容快照；评论正文、头像 URL 或昵称文本，对象变化后仍可追溯。 */
    @TableField("target_content")
    private String targetContent;

    /**
     * 被举报内容作者的对外标识，用于从队列直接跳到账号页处置。
     *
     * <p>评论由 comment-service 反查作者内部编号后换算得到；头像与昵称举报依赖
     * 学生端回传的来源评论标识。反查失败时为空，不阻断举报受理。</p>
     */
    @TableField("target_user_uuid")
    private String targetUserUuid;

    /** 被举报内容作者的昵称快照，仅用于列表辨认；不作为处置依据。 */
    @TableField("target_user_name")
    private String targetUserName;

    /**
     * 来源讨论所属档口 ID，仅评论类举报在提交时反查写入。
     *
     * <p>举报受理按数据范围收敛：食堂经理只能看到并处置来源属于本餐厅的举报。
     * 反查失败、非评论类举报与历史数据保持空值，空值不向食堂经理开放。</p>
     */
    @TableField("source_window_id")
    private Long sourceWindowId;

    /**
     * 来源档口所属餐厅 ID，仅评论类举报在提交时反查写入。
     *
     * <p>与 {@link #sourceWindowId} 同源写入，由商品服务把档口换算成餐厅后回传，
     * 空值含义与档口字段一致。</p>
     */
    @TableField("source_restaurant_id")
    private Long sourceRestaurantId;

    /** 举报类型，取 {@link ReportType} 名称。 */
    @TableField("report_type")
    private String reportType;

    /** 举报人补充说明。 */
    @TableField("reason")
    private String reason;

    /** 队列状态，取 {@link ReportStatus} 名称。 */
    @TableField("status")
    private String status;

    /** 最后受理的管理员 ID。 */
    @TableField("operator_id")
    private Long operatorId;

    /** 举报时间。 */
    @TableField("created_at")
    private LocalDateTime createdAt;

    /** 状态变更时间。 */
    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
