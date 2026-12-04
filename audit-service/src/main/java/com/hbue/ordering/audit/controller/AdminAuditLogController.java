package com.hbue.ordering.audit.controller;

import com.hbue.ordering.audit.model.AuditLogQuery;
import com.hbue.ordering.audit.service.AuditLogService;
import com.hbue.ordering.audit.support.AuditCsvFormatter;
import com.hbue.ordering.audit.vo.AuditLogPageVO;
import com.hbue.ordering.audit.vo.AuditLogVO;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.Audited;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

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
     * 导出文件名中的时间格式。
     */
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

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

    /**
     * 按当前筛选条件导出审计流水 CSV。
     *
     * <p>导出是批量外带审计数据的通道，必须与查询使用同一套条件与脱敏规则；同时自身
     * 也要留痕（{@code AUDIT_EXPORT}），否则「谁把全平台审计导走了」无从回答。</p>
     *
     * <p>条数上限在服务层收敛，超出返回 409 而不是截断：管理员需要知道范围太大，
     * 而不是拿到一份看起来完整、实际少行的文件。</p>
     *
     * @param from        发生时间下界（含）
     * @param to          发生时间上界（不含）
     * @param actorUserId 操作者用户 ID
     * @param action      动作码
     * @param targetType  目标类型
     * @param targetId    目标标识
     * @param outcome     结果 SUCCESS / FAILURE
     * @param keyword     模糊关键词
     * @return CSV 文件字节
     */
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    @GetMapping("/logs/export")
    @Audited(action = "AUDIT_EXPORT", targetType = "AUDIT_LOG", snapshot = false)
    public ResponseEntity<byte[]> export(
            @RequestParam(name = "from", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(name = "to", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(name = "actorUserId", required = false) Long actorUserId,
            @RequestParam(name = "action", required = false) String action,
            @RequestParam(name = "targetType", required = false) String targetType,
            @RequestParam(name = "targetId", required = false) String targetId,
            @RequestParam(name = "outcome", required = false) String outcome,
            @RequestParam(name = "keyword", required = false) String keyword
    ) {
        // 分页参数对导出无意义，传 1/1 占位；Service 只用条件部分。
        List<AuditLogVO> rows = auditLogService.export(new AuditLogQuery(
                from, to, actorUserId, action, targetType, targetId, outcome, keyword, 1, 1));
        byte[] csv = AuditCsvFormatter.toCsv(rows);

        // 文件名只用服务端时间，不含任何用户输入，避免响应头注入。
        String filename = "audit-" + LocalDateTime.now().format(FILE_TIME) + ".csv";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }

    /**
     * 读取审计流水的可查询保留期。
     *
     * <p>页面用它展示口径，避免前端另写一份天数常量。查询与导出共用同一保留期，
     * 因此这里返回的也是导出可见窗口。</p>
     *
     * @return 保留天数
     */
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    @GetMapping("/logs/retention")
    public ApiResponse<Integer> retention() {
        return ApiResponse.success(auditLogService.retentionDays());
    }
}
