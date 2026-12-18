package com.hbue.ordering.user.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.user.api.dto.UserBalanceDeductCommand;
import com.hbue.ordering.user.api.error.UserErrorCode;
import com.hbue.ordering.user.api.vo.UserBalanceDeductResultVO;
import com.hbue.ordering.user.mapper.BalanceRecordMapper;
import com.hbue.ordering.user.mapper.UserMapper;
import com.hbue.ordering.user.model.BalanceRecordDO;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.service.PayPasswordService;
import com.hbue.ordering.user.service.UserBalanceService;
import com.hbue.ordering.user.vo.AdminBalanceRecordPageVO;
import com.hbue.ordering.user.vo.AdminBalanceRecordVO;
import com.hbue.ordering.user.vo.AdminLedgerExportRowVO;
import com.hbue.ordering.user.vo.UserBalanceVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 用户余额业务实现。
 *
 * <p>扣款核心是"先插流水占位、再条件扣款、最后回填余额"：
 * 流水插入依赖唯一键 {@code (user_id, biz_type, biz_ref, change_type)} 充当幂等锁，
 * 并发重复请求中只有一个能插入成功，其余直接返回幂等结果；
 * 条件扣款把"余额充足"交给数据库原子判定，防止并发超扣。
 * 占位流水在事务提交前回填，外部读不到中间状态。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 *
 * @author order-system
 * @date 2026-10-14
 */
@Service
public class UserBalanceServiceImpl extends ServiceImpl<UserMapper, UserDO> implements UserBalanceService {

    private final com.hbue.ordering.user.mapper.BalanceSettlementGuardMapper settlementGuard;

    /**
     * 日志对象。
     */
    private static final Logger log =
            LoggerFactory.getLogger(UserBalanceServiceImpl.class);

    /**
     * 消费类型的余额变动。
     */
    private static final String CHANGE_TYPE_PAY = "PAY";

    /**
     * 管理端余额流水可过滤的变动类型全集。
     *
     * <p>与记账代码实际写入的类型保持一致：RECHARGE 充值、PAY 消费、
     * REFUND 退款、WRITE_OFF 注销放弃余额。不在集合内的 type 一律按参数错误
     * 拒绝，避免拼错类型时静默返回空列表、被误读为「账户没有流水」。</p>
     */
    private static final Set<String> ADMIN_RECORD_TYPES =
            Set.of("RECHARGE", "PAY", "REFUND", "WRITE_OFF");

    /**
     * 流水导出允许勾选的最大账号数。
     *
     * <p>流水行数不像账号清单那样一账号一行；账号越多，单次查询的 IN 集合越大、
     * 命中流水也越不可控。200 个账号已覆盖按班级或单次申诉批次核对的场景，
     * 超出时让管理员分批导出。</p>
     */
    private static final int LEDGER_EXPORT_ACCOUNT_LIMIT = 200;

    /**
     * 单次流水导出的最大行数。
     *
     * <p>与账号导出上限同为 5000：超出时返回 409 而不是截断，避免管理员拿到一份
     * 看起来完整、实际漏账的流水文件。查询时多取一条用于判断是否超限。</p>
     */
    private static final int LEDGER_EXPORT_ROW_LIMIT = 5000;

    /**
     * 用户启用状态。
     */
    private static final Integer USER_STATUS_ENABLED = 1;

    /**
     * 用户数据访问接口。
     */
    private final UserMapper userMapper;

    /**
     * 余额流水数据访问接口。
     */
    private final BalanceRecordMapper balanceRecordMapper;

    /**
     * 支付密码业务服务。
     */
    private final PayPasswordService payPasswordService;

    /**
     * 创建用户余额业务服务。
     *
     * @param userMapper          用户数据访问接口
     * @param balanceRecordMapper 余额流水数据访问接口
     * @param payPasswordService  支付密码业务服务
     */
    public UserBalanceServiceImpl(
            UserMapper userMapper,
            BalanceRecordMapper balanceRecordMapper,
            PayPasswordService payPasswordService,
            com.hbue.ordering.user.mapper.BalanceSettlementGuardMapper settlementGuard
    ) {
        this.settlementGuard = settlementGuard;
        this.userMapper = userMapper;
        this.balanceRecordMapper = balanceRecordMapper;
        this.payPasswordService = payPasswordService;
    }

    /**
     * 查询本人余额与支付密码设置状态。
     *
     * @param userId 当前登录用户 ID
     * @return 余额视图对象
     * @throws BusinessException 用户未登录、停用、删除或不存在时抛出
     */
    @Override
    public UserBalanceVO getMyBalance(Long userId) {
        UserDO user = requireEnabledUser(userId);
        return UserBalanceVO.builder()
                .balance(user.getBalance())
                .payPasswordSet(user.getPayPasswordHash() != null
                        && !user.getPayPasswordHash().isBlank())
                .build();
    }

    /**
     * 管理端按账号查询余额与支付密码设置状态。
     *
     * <p>只读：不锁行、不写库、不记审计。查询条件只排除已注销账号，
     * 封禁中的账号仍可查询——管理员处理申诉或核对退款时正需要看到这类账号。
     * 余额接口本身不含流水与支付密码哈希；流水由
     * {@link #getBalanceRecordsForAdmin} 单独分页返回，避免一次查询把
     * 「看一眼余额」扩成整本资金数据的导出。</p>
     *
     * @param userId 目标账号内部主键
     * @return 余额与支付密码设置状态
     * @throws BusinessException 账号不存在或已注销时抛出
     */
    @Override
    public com.hbue.ordering.user.vo.AdminUserBalanceVO getBalanceForAdmin(Long userId) {
        if (userId == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "用户 ID 不能为空");
        }
        UserDO user = userMapper.selectBalanceById(userId);
        if (user == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "用户不存在");
        }
        return new com.hbue.ordering.user.vo.AdminUserBalanceVO(
                user.getBalance(),
                user.getPayPasswordHash() != null && !user.getPayPasswordHash().isBlank()
        );
    }

    /**
     * 管理端按账号分页查询余额流水。
     *
     * <p>只排除已注销账号：{@code selectBalanceById} 不筛 status，封禁账号也能看到
     * 完整流水，这正是核对退款与处理申诉的场景。翻页用 {@code record_id} 倒序游标，
     * 不使用偏移量——翻页期间新增流水时，偏移分页会重复或漏行。只读、不记审计。</p>
     *
     * @param userId   目标账号内部主键
     * @param type     变动类型过滤，null 表示全部
     * @param beforeId 上一页最后一条流水 ID，null 表示第一页
     * @param limit    每页条数，1–50
     * @return 流水游标分页结果
     */
    @Override
    public AdminBalanceRecordPageVO getBalanceRecordsForAdmin(
            Long userId, String type, Long beforeId, int limit) {
        if (userId == null || userId <= 0) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "用户 ID 不能为空");
        }
        if (userMapper.selectBalanceById(userId) == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "用户不存在");
        }
        if (limit < 1 || limit > 50 || (beforeId != null && beforeId <= 0)) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "流水查询参数无效");
        }
        String changeType = type == null ? null : type.trim();
        if (changeType != null && changeType.isEmpty()) {
            changeType = null;
        }
        if (changeType != null && !ADMIN_RECORD_TYPES.contains(changeType)) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "流水查询参数无效");
        }
        // 多取一条用于判断是否还有下一页，避免额外 COUNT 查询。
        // limit 已校验为 1–50 的整数，拼接进 LIMIT 不存在注入面。
        List<BalanceRecordDO> rows = balanceRecordMapper.selectList(
                new QueryWrapper<BalanceRecordDO>()
                        .eq("user_id", userId)
                        .eq(changeType != null, "change_type", changeType)
                        .lt(beforeId != null, "record_id", beforeId)
                        .orderByDesc("record_id")
                        .last("LIMIT " + (limit + 1))
        );
        boolean hasMore = rows.size() > limit;
        List<AdminBalanceRecordVO> items = rows.stream()
                .limit(limit)
                .map(this::toAdminRecord)
                .toList();
        return new AdminBalanceRecordPageVO(
                items,
                hasMore ? items.getLast().recordId() : null,
                hasMore
        );
    }

    /**
     * 按勾选账号导出余额流水。
     *
     * <p>执行顺序：按勾选顺序去重 → 校验账号数上限 → 解析未注销账号 → 一次 IN 查询
     * 读取流水（多取一条判断行数上限）→ 按勾选顺序与记账先后重排。任何一步失败都
     * 整份导出失败，不返回部分文件。</p>
     *
     * <p>为什么先解析账号再查流水：前端只传对外 UUID，内部主键必须在服务端解析；
     * 同时能识别出已被注销的勾选项，避免导出结果里悄悄少一个人。封禁账号仍然解析
     * 成功——导出的目的正是核对他们的资金记录。</p>
     *
     * @param operatorId 操作者用户 ID
     * @param userUuids  勾选账号的对外标识
     * @return 按勾选顺序排列的流水行
     */
    @Override
    public List<AdminLedgerExportRowVO> exportLedgerForAdmin(
            Long operatorId,
            List<String> userUuids
    ) {
        if (operatorId == null || operatorId <= 0) {
            throw new BusinessException(
                    CommonErrorCode.UNAUTHORIZED,
                    "未登录或登录已过期"
            );
        }

        // 保持勾选顺序：导出文件中账号的先后应与管理员勾选的先后一致。
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        if (userUuids != null) {
            for (String uuid : userUuids) {
                if (uuid != null && !uuid.isBlank()) {
                    unique.add(uuid.trim());
                }
            }
        }
        if (unique.isEmpty()) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "请选择要导出流水的账号");
        }
        if (unique.size() > LEDGER_EXPORT_ACCOUNT_LIMIT) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "流水导出最多选择 " + LEDGER_EXPORT_ACCOUNT_LIMIT + " 个账号"
            );
        }
        List<String> orderedUuids = new ArrayList<>(unique);

        List<UserDO> users = userMapper.selectAdminDirectoryByUuids(orderedUuids);
        Map<String, UserDO> byUuid = new HashMap<>();
        for (UserDO user : users) {
            byUuid.put(user.getUserUuid(), user);
        }
        if (byUuid.size() != orderedUuids.size()) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "部分所选账号不存在或已注销，请刷新后重试"
            );
        }

        List<Long> userIds = new ArrayList<>(orderedUuids.size());
        for (String uuid : orderedUuids) {
            userIds.add(byUuid.get(uuid).getUserId());
        }
        // 多取一条判断是否超过行数上限；limit 为固定常量，不存在注入面。
        List<BalanceRecordDO> records = balanceRecordMapper.selectAdminLedgerByUserIds(
                userIds,
                LEDGER_EXPORT_ROW_LIMIT + 1
        );
        if (records.size() > LEDGER_EXPORT_ROW_LIMIT) {
            throw new BusinessException(
                    CommonErrorCode.CONFLICT,
                    "流水超过 " + LEDGER_EXPORT_ROW_LIMIT + " 条，请减少所选账号"
            );
        }

        // 先按账号分组（SQL 已保证账号内按 record_id 升序），再按勾选顺序展开。
        Map<Long, List<BalanceRecordDO>> byUser = new LinkedHashMap<>();
        for (BalanceRecordDO record : records) {
            byUser.computeIfAbsent(record.getUserId(), key -> new ArrayList<>()).add(record);
        }

        List<AdminLedgerExportRowVO> rows = new ArrayList<>(records.size());
        for (String uuid : orderedUuids) {
            UserDO user = byUuid.get(uuid);
            List<BalanceRecordDO> userRecords = byUser.get(user.getUserId());
            if (userRecords == null) {
                // 勾选的账号没有任何流水：不生成空行，也不伪造 0 元记录。
                continue;
            }
            for (BalanceRecordDO record : userRecords) {
                rows.add(new AdminLedgerExportRowVO(
                        user.getUserUuid(),
                        user.getUserNo(),
                        user.getUsername(),
                        record.getRecordId(),
                        record.getChangeType(),
                        record.getAmount(),
                        record.getBalanceAfter(),
                        record.getBizType(),
                        record.getBizRef(),
                        record.getOriginalBizRef(),
                        record.getRemark(),
                        record.getCreatedAt()
                ));
            }
        }
        return rows;
    }

    /**
     * 把流水持久化对象转换为管理端视图。
     *
     * <p>管理端比本人多返回 {@code bizType} 与 {@code originalBizRef}：
     * 只看 bizRef 单号无法判断这笔钱来自充值、支付还是退款，也无法把退款
     * 与对应的原支付单对上。</p>
     *
     * @param record 流水记录
     * @return 管理端流水视图
     */
    private AdminBalanceRecordVO toAdminRecord(BalanceRecordDO record) {
        return new AdminBalanceRecordVO(
                record.getRecordId(),
                record.getChangeType(),
                record.getAmount(),
                record.getBalanceAfter(),
                record.getBizType(),
                record.getBizRef(),
                record.getOriginalBizRef(),
                record.getRemark(),
                record.getCreatedAt()
        );
    }

    /**
     * 按业务单据扣减余额并幂等记账。
     *
     * <p>流水唯一键冲突不视为失败：那说明同一业务单据已经记过账并完成扣款，
     * 因此对 {@link DuplicateKeyException} 不回滚事务，直接返回幂等结果。</p>
     *
     * @param userId  用户 ID
     * @param command 余额扣款命令
     * @return 扣款结果
     * @throws BusinessException 参数无效、密码校验失败、余额不足或账户不可用时抛出
     */
    @Override
    @Transactional(noRollbackFor = DuplicateKeyException.class)
    public UserBalanceDeductResultVO deduct(
            Long userId,
            UserBalanceDeductCommand command
    ) {
        validate(userId, command);

        String bizType = command.getBizType().trim();
        String bizRef = command.getBizRef().trim();
        BigDecimal amount = command.getAmount();

        var guard = lockSettlement(userId, bizType, bizRef, amount);
        if (Integer.valueOf(1).equals(guard.getClosed()))
            throw new BusinessException(CommonErrorCode.CONFLICT, "支付已关闭，不能继续扣款");

        // 第一重幂等：同一业务单据已记过账时直接返回，且不再校验支付密码。
        BalanceRecordDO existing = selectRecord(userId, bizType, bizRef);
        if (existing != null) {
            if (existing.getAmount().compareTo(amount) != 0)
                throw new BusinessException(CommonErrorCode.CONFLICT, "既有扣款金额不一致");
            return buildIdempotentResult(userId, bizRef, existing);
        }

        // 支付密码是余额支付的第二道凭据，未设置或校验失败都不得扣款。
        payPasswordService.verifyPayPassword(
                userId,
                command.getPayPassword()
        );

        // 第二重幂等：先插流水占位，唯一键冲突即代表并发重复请求。
        BalanceRecordDO record = new BalanceRecordDO();
        record.setUserId(userId);
        record.setChangeType(CHANGE_TYPE_PAY);
        record.setAmount(amount);
        // 占位值，扣款成功后在同一事务内回填真实余额，提交前外部不可见。
        record.setBalanceAfter(BigDecimal.ZERO);
        record.setBizType(bizType);
        record.setBizRef(bizRef);
        record.setRemark(command.getRemark());
        record.setCreatedAt(LocalDateTime.now());
        try {
            balanceRecordMapper.insert(record);
        } catch (DuplicateKeyException exception) {
            // 唯一键冲突说明对端事务已提交同号流水；必须当前读回查，普通快照读会停留在冲突前的视图。
            BalanceRecordDO concurrent = balanceRecordMapper.selectPayForUpdate(userId, bizType, bizRef);
            if (concurrent == null) {
                // 非业务单据冲突（例如主键异常），按真实故障抛出。
                throw exception;
            }
            log.info("余额扣款命中幂等重放，userId={}，bizRef={}", userId, bizRef);
            return buildIdempotentResult(userId, bizRef, concurrent);
        }

        // 第三重幂等：条件扣款，余额不足或账号不可用时受影响行数为 0。
        int affected = userMapper.deductBalance(userId, amount);
        if (affected == 0) {
            // 抛异常回滚本次占位流水，避免留下"有流水但没扣款"的假账。
            throw insufficientBalance(userId);
        }

        BigDecimal balanceAfter = readBalance(userId);
        balanceRecordMapper.updateBalanceAfter(
                record.getRecordId(),
                balanceAfter
        );
        log.info("余额扣款成功，userId={}，bizRef={}，金额={}，扣后余额={}",
                userId, bizRef, amount, balanceAfter);

        return UserBalanceDeductResultVO.builder()
                .userId(userId)
                .bizRef(bizRef)
                .amount(amount)
                .balanceAfter(balanceAfter)
                .idempotent(false)
                .build();
    }

    /**
     * 校验扣款入参。
     *
     * @param userId  用户 ID
     * @param command 余额扣款命令
     */
    private void validate(Long userId, UserBalanceDeductCommand command) {
        if (userId == null || userId <= 0) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "用户 ID 不能为空"
            );
        }
        if (command == null) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "扣款参数不能为空"
            );
        }
        if (command.getBizType() == null || command.getBizType().isBlank()
                || command.getBizRef() == null || command.getBizRef().isBlank()) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "业务类型与业务单据引用不能为空"
            );
        }
        if (!command.getBizType().trim().matches("[A-Z][A-Z0-9_]{0,31}")
                || !command.getBizRef().trim().matches("[A-Za-z0-9_-]{1,64}"))
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "业务结算引用无效");
        if (command.getAmount() == null || command.getAmount().scale() > 2
                || command.getAmount().compareTo(new BigDecimal("99999999.99")) > 0
                || command.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "扣款金额必须大于 0"
            );
        }
    }

    /**
     * 查询同一业务单据的既有流水。
     *
     * @param userId  用户 ID
     * @param bizType 业务类型
     * @param bizRef  业务单据引用
     * @return 既有流水，不存在时返回 null
     */
    private BalanceRecordDO selectRecord(
            Long userId,
            String bizType,
            String bizRef
    ) {
        return balanceRecordMapper.selectOne(
                new QueryWrapper<BalanceRecordDO>()
                        .eq("user_id", userId)
                        .eq("biz_type", bizType)
                        .eq("biz_ref", bizRef)
                        .eq("change_type", CHANGE_TYPE_PAY)
        );
    }

    /**
     * 读取用户当前余额。
     *
     * <p>使用加锁当前读而非快照读：并发扣款时快照可能看不到其他事务已提交的扣减，
     * 会把偏高的旧余额写进流水 balance_after，造成账实不符。</p>
     *
     * @param userId 用户 ID
     * @return 当前余额
     */
    private BigDecimal readBalance(Long userId) {
        UserDO user = userMapper.selectBalanceForUpdate(userId);
        return user == null ? BigDecimal.ZERO : user.getBalance();
    }

    /**
     * 查询启用且未删除的用户，不存在时按资源不存在处理。
     *
     * @param userId 用户 ID
     * @return 用户持久化对象
     */
    private UserDO requireEnabledUser(Long userId) {
        if (userId == null) {
            throw new BusinessException(
                    CommonErrorCode.UNAUTHORIZED,
                    "未登录或登录已过期"
            );
        }
        UserDO user = userMapper.selectBalanceById(userId);
        if (user == null || !USER_STATUS_ENABLED.equals(user.getStatus())) {
            throw new BusinessException(
                    CommonErrorCode.NOT_FOUND,
                    "用户不存在"
            );
        }
        return user;
    }

    /**
     * 构造余额不足或账号不可用的业务异常。
     *
     * @param userId 用户 ID
     * @return 业务异常
     */
    private BusinessException insufficientBalance(Long userId) {
        UserDO user = userMapper.selectBalanceById(userId);
        if (user == null || !USER_STATUS_ENABLED.equals(user.getStatus())) {
            return new BusinessException(
                    CommonErrorCode.NOT_FOUND,
                    "用户不存在"
            );
        }
        return new BusinessException(UserErrorCode.BALANCE_NOT_ENOUGH);
    }

    /**
     * 构造幂等重放结果。
     *
     * @param userId   用户 ID
     * @param bizRef   业务单据引用
     * @param existing 既有流水
     * @return 幂等结果
     */
    private UserBalanceDeductResultVO buildIdempotentResult(
            Long userId,
            String bizRef,
            BalanceRecordDO existing
    ) {
        return UserBalanceDeductResultVO.builder()
                .userId(userId)
                .bizRef(bizRef)
                .amount(existing.getAmount())
                .balanceAfter(existing.getBalanceAfter())
                .idempotent(true)
                .build();
    }

    private com.hbue.ordering.user.model.BalanceSettlementGuardDO lockSettlement(Long id, String type, String ref, BigDecimal amount) {
        settlementGuard.ensure(id, type, ref, amount);
        var row = settlementGuard.lock(id, type, ref);
        if (row == null || row.getAmount() == null || row.getAmount().compareTo(amount) != 0)
            throw new BusinessException(CommonErrorCode.CONFLICT, "结算金额不一致");
        return row;
    }

    @Override
    @Transactional
    public String closeSettlement(Long id, com.hbue.ordering.user.api.dto.BalanceCloseCommand command) {
        if (id == null || id <= 0 || command == null || !"PAYMENT".equals(command.bizType())
                || command.bizRef() == null || !command.bizRef().matches("[A-Za-z0-9_-]{1,64}")
                || command.amount() == null || command.amount().signum() <= 0 || command.amount().scale() > 2
                || command.amount().compareTo(new BigDecimal("99999999.99")) > 0)
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "无效的结算关闭请求");
        lockSettlement(id, command.bizType(), command.bizRef(), command.amount());
        var paid = selectRecord(id, command.bizType(), command.bizRef());
        if (paid != null) {
            if (paid.getAmount().compareTo(command.amount()) != 0)
                throw new BusinessException(CommonErrorCode.CONFLICT, "既有扣款金额不一致");
            return "PAID";
        }
        settlementGuard.close(id, command.bizType(), command.bizRef());
        return "CLOSED";
    }
}
