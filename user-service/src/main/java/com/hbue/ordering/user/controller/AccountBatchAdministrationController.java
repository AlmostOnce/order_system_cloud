package com.hbue.ordering.user.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.Audited;
import com.hbue.ordering.user.dto.request.AccountExportRequest;
import com.hbue.ordering.user.dto.request.AccountImportRequest;
import com.hbue.ordering.user.service.AccountBatchService;
import com.hbue.ordering.user.service.UserDirectoryService;
import com.hbue.ordering.user.support.AccountCsvFormatter;
import com.hbue.ordering.user.vo.AccountImportResultVO;
import com.hbue.ordering.user.vo.AdminUserSummaryVO;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 管理端账号批量导入导出接口。
 *
 * <p>只对系统管理员开放，且边界明确：导出按当前筛选条件输出脱敏账号清单；导入只更新
 * 已有账号的角色与状态，不创建账号、不修改数据范围。创建账号涉及初始密码、邮箱验证
 * 等完整生命周期，不能通过批量文件绕过；数据范围由业务管理角色授予，也不属于账号
 * 技术角色的职责。</p>
 *
 * <p>导出与导入都写审计：导出是整份账号清单外带的通道，必须能回答「谁导走了什么范围」；
 * 导入的每条实际变更还会分别写入 {@code USER_STATUS_UPDATE} / {@code USER_ROLE_ASSIGN}，
 * 批量动作本身另记 {@code ACCOUNT_IMPORT}，便于从两个视角溯源。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@Validated
@RestController
@Tag(name = "账号批量管理")
@RequestMapping("/users/admin")
@PreAuthorize("hasRole('SYSTEM_ADMIN')")
public class AccountBatchAdministrationController {

    /**
     * 导出文件名中的时间格式。
     */
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /**
     * 账号目录业务服务，复用列表的筛选与脱敏规则。
     */
    private final UserDirectoryService userDirectoryService;

    /**
     * 账号批量导入业务服务。
     */
    private final AccountBatchService accountBatchService;

    /**
     * 创建账号批量导入导出接口。
     *
     * @param userDirectoryService 账号目录业务服务
     * @param accountBatchService  账号批量导入业务服务
     */
    public AccountBatchAdministrationController(
            UserDirectoryService userDirectoryService,
            AccountBatchService accountBatchService
    ) {
        this.userDirectoryService = userDirectoryService;
        this.accountBatchService = accountBatchService;
    }

    /**
     * 按当前筛选条件导出账号目录 CSV。
     *
     * <p>条件与目录列表完全一致，导出的就是页面上能看到的范围；邮箱保持脱敏，
     * 导出不会成为还原完整邮箱的旁路。超过 5000 条时服务层返回 409，不截断。</p>
     *
     * @param jwt      当前登录操作者 JWT
     * @param keyword  关键词，可为空
     * @param userUuid 账号对外标识精确筛选，可为空；与列表同源
     * @param roleCode 角色编码筛选，可为空
     * @param status   状态筛选：1 启用、0 封禁，可为空
     * @return CSV 文件字节
     */
    @GetMapping("/directory/export")
    @Audited(action = "ACCOUNT_EXPORT", targetType = "ACCOUNT_DIRECTORY", snapshot = false)
    public ResponseEntity<byte[]> exportDirectory(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "userUuid", required = false) String userUuid,
            @RequestParam(name = "roleCode", required = false) String roleCode,
            @RequestParam(name = "status", required = false) Integer status
    ) {
        List<AdminUserSummaryVO> rows = userDirectoryService.exportDirectory(
                operatorId(jwt),
                keyword,
                userUuid,
                roleCode,
                status
        );
        byte[] csv = AccountCsvFormatter.toCsv(rows);

        // 文件名只用服务端时间，不含用户输入，避免响应头注入。
        String filename = "accounts-" + LocalDateTime.now().format(FILE_TIME) + ".csv";
        return csvResponse(filename, csv);
    }

    /**
     * 按勾选账号导出账号信息 CSV。
     *
     * <p>使用 POST 而不是继续扩充 GET 查询串：勾选数量可达服务端上限，账号标识
     * 逐个拼进 URL 会触发长度限制。导出的仍是脱敏摘要，邮箱不可还原；账号集合按
     * 勾选顺序排列，缺失或已注销的勾选项会整体失败而不是静默少行。</p>
     *
     * @param jwt     当前登录操作者 JWT
     * @param request 勾选账号的对外标识列表
     * @return CSV 文件字节
     */
    @PostMapping("/directory/export")
    @Audited(action = "ACCOUNT_EXPORT", targetType = "ACCOUNT_DIRECTORY", snapshot = false)
    public ResponseEntity<byte[]> exportSelectedAccounts(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody AccountExportRequest request
    ) {
        List<AdminUserSummaryVO> rows = userDirectoryService.exportSelectedAccounts(
                operatorId(jwt),
                request.getUserUuids()
        );
        byte[] csv = AccountCsvFormatter.toCsv(rows);
        String filename = "accounts-selected-" + LocalDateTime.now().format(FILE_TIME) + ".csv";
        return csvResponse(filename, csv);
    }

    /**
     * 预览批量导入结果，不写库。
     *
     * @param jwt     当前登录操作者 JWT
     * @param request CSV 全文
     * @return 逐行匹配与校验结果
     */
    @PostMapping("/directory/import/preview")
    public ApiResponse<AccountImportResultVO> previewImport(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody AccountImportRequest request
    ) {
        return ApiResponse.success(
                accountBatchService.preview(operatorId(jwt), request.getCsv())
        );
    }

    /**
     * 执行批量导入。
     *
     * <p>服务端会重新解析与校验，不信任预览结果；存在错误行时整份不执行并返回 400。</p>
     *
     * @param jwt     当前登录操作者 JWT
     * @param request CSV 全文
     * @return 逐行执行结果
     */
    @PostMapping("/directory/import")
    @Audited(action = "ACCOUNT_IMPORT", targetType = "ACCOUNT", snapshot = false)
    public ApiResponse<AccountImportResultVO> applyImport(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody AccountImportRequest request
    ) {
        return ApiResponse.success(
                accountBatchService.apply(operatorId(jwt), request.getCsv())
        );
    }

    /**
     * 从已通过资源服务器校验的 JWT 中取出当前操作者 ID。
     *
     * @param jwt 当前登录操作者 JWT
     * @return 操作者用户 ID
     */
    private Long operatorId(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());
    }

    /**
     * 组装 CSV 下载响应。
     *
     * <p>两条导出路径共用：统一 UTF-8 内容类型与附件文件名，避免一处修改后
     * 两种导出出现不同的下载行为。文件名必须由调用方用服务端时间生成，
     * 不得拼接用户输入。</p>
     *
     * @param filename 附件文件名
     * @param csv      CSV 字节
     * @return 下载响应
     */
    private ResponseEntity<byte[]> csvResponse(String filename, byte[] csv) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }
}
