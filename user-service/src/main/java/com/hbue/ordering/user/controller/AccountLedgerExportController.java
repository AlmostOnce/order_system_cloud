package com.hbue.ordering.user.controller;

import com.hbue.ordering.common.web.audit.Audited;
import com.hbue.ordering.user.dto.request.AccountExportRequest;
import com.hbue.ordering.user.service.UserBalanceService;
import com.hbue.ordering.user.support.BalanceLedgerCsvFormatter;
import com.hbue.ordering.user.vo.AdminLedgerExportRowVO;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 管理端余额流水批量导出接口。
 *
 * <p>只对系统管理员开放，并且只导出管理员逐个勾选的账号：流水是全体学生的资金
 * 明细，不能像账号清单那样按筛选条件一次性带出全平台数据。导出内容包括账号身份
 * 与每条流水的变动类型、金额、变动后余额、业务单号，封禁账号同样可导出；
 * 已注销账号视为不可解析，整份导出失败。</p>
 *
 * <p>导出属于资金数据外带，必须写审计 {@code ACCOUNT_LEDGER_EXPORT}，能回答
 * 「谁把哪些账号的流水导走了」。条数上限由业务层固定，超出返回 409 而不是截断，
 * 避免管理员拿到漏账的文件。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@Validated
@RestController
@Tag(name = "账号流水导出")
@RequestMapping("/users/admin/ledger")
@PreAuthorize("hasRole('SYSTEM_ADMIN')")
public class AccountLedgerExportController {

    /**
     * 导出文件名中的时间格式。
     */
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /**
     * 余额业务服务，负责账号解析、上限校验与流水读取。
     */
    private final UserBalanceService userBalanceService;

    /**
     * 创建流水导出接口。
     *
     * @param userBalanceService 余额业务服务
     */
    public AccountLedgerExportController(UserBalanceService userBalanceService) {
        this.userBalanceService = userBalanceService;
    }

    /**
     * 按勾选账号导出余额流水 CSV。
     *
     * <p>使用 POST 传递账号集合：勾选项可能较多，逐个拼进查询串会超出 URL 长度。
     * 请求体只含对外 UUID，内部主键由服务端解析，前端不能越权指定内部账号。</p>
     *
     * @param jwt     当前登录操作者 JWT
     * @param request 勾选账号的对外标识列表
     * @return CSV 文件字节
     */
    @PostMapping("/export")
    @Audited(action = "ACCOUNT_LEDGER_EXPORT", targetType = "BALANCE_LEDGER", snapshot = false)
    public ResponseEntity<byte[]> exportLedger(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody AccountExportRequest request
    ) {
        List<AdminLedgerExportRowVO> rows = userBalanceService.exportLedgerForAdmin(
                Long.valueOf(jwt.getSubject()),
                request.getUserUuids()
        );
        byte[] csv = BalanceLedgerCsvFormatter.toCsv(rows);

        // 文件名只用服务端时间，不含用户输入，避免响应头注入。
        String filename = "balance-records-" + LocalDateTime.now().format(FILE_TIME) + ".csv";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }
}
