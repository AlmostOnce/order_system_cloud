package com.hbue.ordering.audit.controller;

import com.hbue.ordering.audit.model.AuditLogQuery;
import com.hbue.ordering.audit.service.AuditLogService;
import com.hbue.ordering.audit.vo.AuditLogPageVO;
import com.hbue.ordering.common.response.ApiResponse;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

/**
 * 管理端系统日志（审计流水）查询接口。
 *
 * <p>只读，且只对系统管理员开放。审计里含全平台账号变更、范围授予与资金操作，
 * 对总经理开放等于给了越权探测地图；若以后运营上确实需要「餐厅经理看自己档口被谁改过」，
 * 那应该另做窄口径的业务变更记录，而不是放开这张全量表。</p>
 *
 * <p>本接口不提供任何删除或修改能力，对应的数据库账号也没有这两个权限。</p>
 *
 * <p>网关侧路径为 {@code /api/audit/admin/logs}，剥离 {@code /api} 后与本类的
 * {@code /audit/admin} 前缀 + {@code /logs} 对上。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@RestController
@RequestMapping("/audit/admin")
public class AdminAuditLogController {

    /**
     * 审计流水服务。
     */
    private final AuditLogService auditLogService;

    /**
     * 创建查询接口。
     *
     * @param auditLogService 审计流水服务
     */
    public AdminAuditLogController(AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
    }

    /**
     * 分页查询审计流水。
     *
     * @param from        发生时间下界（含）
     * @param to          发生时间上界（不含）
     * @param actorUserId 操作者用户 ID
     * @param action      动作码
     * @param targetType  目标类型
     * @param targetId    目标标识
     * @param outcome     结果 SUCCESS / FAILURE
     * @param keyword     模糊关键词
     * @param page        页码，从 1 开始
     * @param size        每页条数，服务端上限 200
     * @return 分页审计流水
     */
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    @GetMapping("/logs")
    public ApiResponse<AuditLogPageVO> logs(
            @RequestParam(name = "from", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(name = "to", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(name = "actorUserId", required = false) Long actorUserId,
            @RequestParam(name = "action", required = false) String action,
            @RequestParam(name = "targetType", required = false) String targetType,
            @RequestParam(name = "targetId", required = false) String targetId,
            @RequestParam(name = "outcome", required = false) String outcome,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "page", required = false, defaultValue = "1") int page,
            @RequestParam(name = "size", required = false, defaultValue = "20") int size
    ) {
        return ApiResponse.success(auditLogService.query(new AuditLogQuery(
                from, to, actorUserId, action, targetType, targetId, outcome, keyword, page, size)));
    }
}
