package com.hbue.ordering.statistics.model;

import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 预聚合物化元数据行（对应 {@code statistics_preagg_meta} 固定单行）。
 *
 * <p>记录已完整物化的自然日闭区间与版本号：报表服务据此判断请求区间能否走预聚合；
 * 物化、重建或对账修复后版本递增，使管理端报表短时缓存失效。字段全部允许为空或零，
 * 用于表达「尚未完成任何物化」的初始状态，调用方必须显式判空而不是假定元数据已存在。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Data
public class PreAggMetaDO {

    /**
     * 固定单行主键，当前恒为 1。
     */
    private Integer metaId;

    /**
     * 已完整物化的最早自然日（含）；没有任何已结束事实日时为空。
     */
    private LocalDate firstMaterializedDate;

    /**
     * 已完整物化的最晚自然日（含）；只推进到已结束的自然日（业务时区昨天）。
     */
    private LocalDate lastMaterializedDate;

    /**
     * 预聚合版本号，每次物化/重建/修复后递增，用作报表缓存失效依据。
     */
    private Long version;

    /**
     * 最近一次与事实表对账的时间。
     */
    private LocalDateTime lastReconciledAt;

    /**
     * 最近一次对账发现的差异项数；0 表示对账通过。
     */
    private Integer diffCount;
}
