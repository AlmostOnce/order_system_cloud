package com.hbue.ordering.user.model;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 按举报对象聚合后的队列行。
 *
 * <p>仅作为 Mapper 的查询结果承载对象；对外 VO 由 Service 把类型代码翻译成中文展示名，
 * 避免数据库列直接暴露给前端。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Data
public class ReportAggregateDO {

    /** 举报对象类型代码。 */
    private String targetType;

    /** 对象公开标识。 */
    private String targetId;

    /** 举报时留下的内容快照；管理员列表直接展示，不回查已被编辑或撤回的对象。 */
    private String targetContent;

    /** 该对象收到的举报类型，逗号分隔。 */
    private String reportTypes;

    /** 累计举报次数。 */
    private Long reportCount;

    /** 最近一次举报时间。 */
    private LocalDateTime lastReportedAt;

    /** 状态优先级：0 待受理，1 处理中，2 已处置，3 已驳回。 */
    private Integer statusRank;
}
