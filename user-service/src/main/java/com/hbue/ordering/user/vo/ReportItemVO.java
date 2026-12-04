package com.hbue.ordering.user.vo;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端举报队列行：一个被举报对象一行，而不是一条举报一行。
 *
 * <p>前端按 {@code reportCount} 倒序展示；类型列表与状态都给中文展示名，
 * 页面不再重复维护枚举映射。</p>
 *
 * @param targetType     对象类型代码
 * @param targetTypeLabel 对象类型中文名
 * @param targetId       对象公开标识
 * @param targetContent  被举报内容快照
 * @param targetUserUuid 被举报内容作者的对外标识，未定位时为 null
 * @param targetUserName 被举报内容作者的昵称快照，未定位时为空串
 * @param reporterCount  参与举报的去重人数
 * @param reportTypes    收到的举报类型中文名
 * @param reportCount    累计举报次数
 * @param status         当前状态代码
 * @param statusLabel    当前状态中文名
 * @param lastReportedAt 最近举报时间
 * @author order-system
 * @date 2026-12-03
 */
public record ReportItemVO(
        String targetType,
        String targetTypeLabel,
        String targetId,
        String targetContent,
        String targetUserUuid,
        String targetUserName,
        long reporterCount,
        List<String> reportTypes,
        long reportCount,
        String status,
        String statusLabel,
        LocalDateTime lastReportedAt
) {
}
