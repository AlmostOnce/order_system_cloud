package com.hbue.ordering.user.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.role.RoleCode;
import com.hbue.ordering.user.mapper.UserMapper;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.service.AccountBatchService;
import com.hbue.ordering.user.service.UserService;
import com.hbue.ordering.user.support.AccountImportCsv;
import com.hbue.ordering.user.vo.AccountImportResultVO;
import com.hbue.ordering.user.vo.AccountImportRowVO;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 账号批量导入业务实现。
 *
 * <p>流程分为解析、匹配与校验、执行三段。匹配只读取已有账号：同一标识命中多条时
 * 拒绝该行，要求管理员改用永久用户号，不替人猜测目标；匹配后复用单条接口现有的
 * 角色/状态服务，从而继承「禁止修改本人角色」「禁止封禁最后一个启用的系统管理员」
 * 「角色变更递增凭据版本」等全部约束与审计，不在批量通道里另写一套规则。</p>
 *
 * <p>执行策略：校验阶段发现任一行错误时整份不执行（返回 400），避免产生「改了一半」
 * 的文件；全部通过后逐行提交，先状态后角色——解封与改角色同时出现时，只有先解封，
 * 账号才满足角色变更要求的启用状态。执行期间因并发被服务层拒绝的行只标记该行失败，
 * 其余行继续，最终逐行返回结果。整个过程不使用跨行事务：批量操作的目标就是逐行
 * 可报告，单行失败不应回滚已经成功的行。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@Service
public class AccountBatchServiceImpl extends ServiceImpl<UserMapper, UserDO> implements AccountBatchService {

    /**
     * 账号状态：启用。
     */
    private static final Integer STATUS_ENABLED = 1;

    /**
     * 账号状态：封禁。
     */
    private static final Integer STATUS_DISABLED = 0;

    /**
     * 系统管理员角色编码。
     */
    private static final String ROLE_SYSTEM_ADMIN = RoleCode.SYSTEM_ADMIN.getCode();

    /**
     * 账号数据访问接口。
     */
    private final UserMapper userMapper;

    /**
     * 用户业务服务，复用单条角色/状态变更的全部校验与审计。
     */
    private final UserService userService;

    /**
     * 创建账号批量导入业务实现。
     *
     * @param userMapper  账号数据访问接口
     * @param userService 用户业务服务
     */
    public AccountBatchServiceImpl(UserMapper userMapper, UserService userService) {
        this.userMapper = userMapper;
        this.userService = userService;
    }

    /**
     * 预览导入结果，不写库。
     *
     * @param operatorId 操作者用户 ID
     * @param csv        CSV 全文
     * @return 逐行匹配与校验结果
     */
    @Override
    public AccountImportResultVO preview(Long operatorId, String csv) {
        return process(operatorId, csv, false);
    }

    /**
     * 执行导入。
     *
     * @param operatorId 操作者用户 ID
     * @param csv        CSV 全文
     * @return 逐行执行结果
     */
    @Override
    public AccountImportResultVO apply(Long operatorId, String csv) {
        return process(operatorId, csv, true);
    }

    /**
     * 预览与执行的公共流程。
     *
     * @param operatorId 操作者用户 ID
     * @param csv        CSV 全文
     * @param execute    是否真正写库
     * @return 逐行结果
     */
    private AccountImportResultVO process(Long operatorId, String csv, boolean execute) {
        if (operatorId == null) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "未登录或登录已过期");
        }
        List<AccountImportCsv.Row> rows = AccountImportCsv.parse(csv);

        // 启用中的系统管理员数量只查一次，并在校验中模拟本文件的封禁；
        // 否则同一文件连续封禁多个管理员时，每行都读到封禁前的数量而误判通过。
        long[] remainingAdmins = {userMapper.countEnabledSystemAdmins()};
        Map<Long, Integer> accountLines = new HashMap<>();
        List<Candidate> candidates = new ArrayList<>(rows.size());
        for (AccountImportCsv.Row row : rows) {
            candidates.add(validate(operatorId, row, accountLines, remainingAdmins));
        }

        int errorCount = countErrors(candidates);
        if (execute && errorCount > 0) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "存在 " + errorCount + " 行未通过校验，本次未执行任何变更"
            );
        }

        if (execute) {
            for (Candidate candidate : candidates) {
                if (candidate.changed && candidate.errors.isEmpty()) {
                    executeRow(operatorId, candidate);
                }
            }
        }

        return buildResult(candidates);
    }

    /**
     * 校验单行并匹配账号。
     *
     * @param operatorId      操作者用户 ID
     * @param row             已通过字段校验的导入行
     * @param accountLines    已匹配账号到首次出现行号，用于发现不同标识指向同一账号
     * @param remainingAdmins 启用中的系统管理员数量，校验过程中会模拟扣减
     * @return 校验后的候选行
     */
    private Candidate validate(
            Long operatorId,
            AccountImportCsv.Row row,
            Map<Long, Integer> accountLines,
            long[] remainingAdmins
    ) {
        List<String> errors = new ArrayList<>(row.errors());
        UserDO user = null;

        // 字段错误也继续匹配账号：预览时把「账号是谁」一并显示，管理员改起来更快。
        if (row.identifier() != null) {
            List<UserDO> matches = userMapper.selectImportMatches(row.identifier());
            if (matches.isEmpty()) {
                errors.add("未找到匹配账号；批量导入只更新已有账号");
            } else if (matches.size() > 1) {
                errors.add("匹配到多个账号，请改用用户号");
            } else {
                user = matches.get(0);
                if (user.getDeletedAt() != null) {
                    errors.add("账号已注销");
                } else if (user.getDeletionRequestedAt() != null) {
                    errors.add("账号正在注销处理中");
                } else if (operatorId.equals(user.getUserId())) {
                    // 与单条接口的硬约束一致：任何针对本人的批量变更都拒绝，
                    // 避免管理员把自己封禁或降权后无法继续操作。
                    errors.add("不能对本人执行批量变更");
                } else {
                    Integer firstLine = accountLines.putIfAbsent(user.getUserId(), row.line());
                    if (firstLine != null) {
                        errors.add("与第 " + firstLine + " 行指向同一账号");
                    }
                }
            }
        }

        Integer currentStatus = user == null ? null : user.getStatus();
        String currentRoleCode = user == null ? null : user.getRoleCode();

        // 账号状态相关的校验只在「已唯一匹配且字段无错」时进行：
        // 已报错的行不会执行，不应再消耗最后一次管理员保护的名额。
        if (user != null && errors.isEmpty()) {
            Integer effectiveStatus = row.status() != null ? row.status() : currentStatus;
            if (row.roleCode() != null && !STATUS_ENABLED.equals(effectiveStatus)) {
                errors.add("只能为启用状态的账号修改角色；请先解封");
            }
            if (STATUS_DISABLED.equals(row.status()) && STATUS_DISABLED.equals(currentStatus)
                    && !Objects.equals(row.bannedUntil(), user.getBannedUntil())) {
                // 单条状态接口对相同状态幂等返回，不会修改截止时间；
                // 这里提前拒绝，避免管理员以为改期成功而实际什么都没发生。
                errors.add("账号已封禁；调整封禁截止时间请先解封后重新封禁");
            }
            if (STATUS_DISABLED.equals(row.status())
                    && STATUS_ENABLED.equals(currentStatus)
                    && ROLE_SYSTEM_ADMIN.equals(currentRoleCode)) {
                if (remainingAdmins[0] <= 1) {
                    errors.add("禁止封禁最后一个启用的系统管理员");
                } else {
                    remainingAdmins[0] -= 1;
                }
            }
        }

        boolean roleChanged = user != null && row.roleCode() != null
                && !row.roleCode().equals(currentRoleCode);
        boolean statusChanged = user != null && row.status() != null
                && !row.status().equals(currentStatus);
        boolean changed = errors.isEmpty() && (roleChanged || statusChanged);

        return new Candidate(row, user, currentStatus, currentRoleCode, changed, errors);
    }

    /**
     * 执行单行变更：先状态，后角色。
     *
     * <p>两步分别捕获业务异常：状态被拒时角色不再尝试（目标是启用的前提已不成立）；
     * 状态成功而角色失败时保留已完成的变更，并把失败原因与「哪一步没做」写进行错误，
     * 让管理员据此补操作，而不是误以为整行都没生效。</p>
     *
     * @param operatorId 操作者用户 ID
     * @param candidate  校验通过的候选行
     */
    private void executeRow(Long operatorId, Candidate candidate) {
        boolean statusDone = false;
        boolean roleDone = false;
        if (candidate.row.status() != null
                && !candidate.row.status().equals(candidate.currentStatus)) {
            try {
                userService.updateUserStatus(
                        operatorId,
                        candidate.user.getUserId(),
                        candidate.row.status(),
                        STATUS_DISABLED.equals(candidate.row.status())
                                ? candidate.row.bannedUntil()
                                : null
                );
                statusDone = true;
            } catch (BusinessException ex) {
                candidate.errors.add("状态未更新：" + ex.getMessage());
                return;
            }
        }
        if (candidate.row.roleCode() != null
                && !candidate.row.roleCode().equals(candidate.currentRoleCode)) {
            try {
                userService.assignRole(
                        operatorId,
                        candidate.user.getUserId(),
                        candidate.row.roleCode()
                );
                roleDone = true;
            } catch (BusinessException ex) {
                candidate.errors.add("角色未更新：" + ex.getMessage());
            }
        }
        candidate.applied = statusDone || roleDone;
    }

    /**
     * 统计存在错误的行数。
     *
     * @param candidates 候选行
     * @return 错误行数
     */
    private int countErrors(List<Candidate> candidates) {
        int count = 0;
        for (Candidate candidate : candidates) {
            if (!candidate.errors.isEmpty()) {
                count += 1;
            }
        }
        return count;
    }

    /**
     * 汇总逐行结果。
     *
     * @param candidates 候选行
     * @return 导入结果
     */
    private AccountImportResultVO buildResult(List<Candidate> candidates) {
        List<AccountImportRowVO> rows = new ArrayList<>(candidates.size());
        int errorCount = 0;
        int changeCount = 0;
        int appliedCount = 0;
        for (Candidate candidate : candidates) {
            if (!candidate.errors.isEmpty()) {
                errorCount += 1;
            }
            if (candidate.changed) {
                changeCount += 1;
            }
            if (candidate.applied) {
                appliedCount += 1;
            }
            rows.add(new AccountImportRowVO(
                    candidate.row.line(),
                    candidate.row.identifier(),
                    candidate.user == null ? null : candidate.user.getUsername(),
                    candidate.currentRoleCode,
                    statusLabel(candidate.currentStatus),
                    candidate.row.roleCode(),
                    statusLabel(candidate.row.status()),
                    candidate.user != null,
                    candidate.changed,
                    candidate.applied,
                    List.copyOf(candidate.errors)
            ));
        }
        return new AccountImportResultVO(
                rows.size(),
                rows.size() - errorCount,
                changeCount,
                errorCount,
                appliedCount,
                List.copyOf(rows)
        );
    }

    /**
     * 状态码转中文标签。
     *
     * @param status 状态码
     * @return 启用/封禁；未知或为空时返回 null
     */
    private String statusLabel(Integer status) {
        if (STATUS_ENABLED.equals(status)) {
            return "启用";
        }
        if (STATUS_DISABLED.equals(status)) {
            return "封禁";
        }
        return null;
    }

    /**
     * 单行校验结果。
     *
     * <p>{@code errors} 在校验阶段确定，执行阶段可能追加并发失败原因；
     * {@code applied} 表示至少有一项变更已经写入数据库。</p>
     */
    private static final class Candidate {

        /**
         * 原始导入行。
         */
        private final AccountImportCsv.Row row;

        /**
         * 匹配到的账号；未唯一匹配时为 null。
         */
        private final UserDO user;

        /**
         * 账号当前状态。
         */
        private final Integer currentStatus;

        /**
         * 账号当前角色编码。
         */
        private final String currentRoleCode;

        /**
         * 是否在全部校验通过后仍需变更。
         */
        private final boolean changed;

        /**
         * 行内错误，校验错误与执行失败共用。
         */
        private final List<String> errors;

        /**
         * 是否已实际写入至少一项变更。
         */
        private boolean applied;

        /**
         * 创建候选行。
         *
         * @param row             原始导入行
         * @param user            匹配到的账号
         * @param currentStatus   账号当前状态
         * @param currentRoleCode 账号当前角色编码
         * @param changed         是否需要变更
         * @param errors          行内错误
         */
        private Candidate(
                AccountImportCsv.Row row,
                UserDO user,
                Integer currentStatus,
                String currentRoleCode,
                boolean changed,
                List<String> errors
        ) {
            this.row = row;
            this.user = user;
            this.currentStatus = currentStatus;
            this.currentRoleCode = currentRoleCode;
            this.changed = changed;
            this.errors = errors;
        }
    }
}
