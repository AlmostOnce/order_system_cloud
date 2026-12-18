package com.hbue.ordering.user.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.api.dto.UserBalanceDeductCommand;
import com.hbue.ordering.user.api.vo.UserBalanceDeductResultVO;
import com.hbue.ordering.user.vo.UserBalanceVO;

/**
 * 用户余额业务服务。
 *
 * <p>余额作为支付渠道接入 payment-service，但扣款与记账留在 user-service：
 * 改 {@code users.balance} 与写 {@code balance_records} 在同一本地事务内完成，
 * 不跨服务做分布式事务（见架构文档 §6.4）。</p>
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 *
 * @author order-system
 * @date 2026-10-14
 */
public interface UserBalanceService extends IService<UserDO> {
    /**
     * 与扣款同一持久屏障互斥；返回 PAID 或 CLOSED，异常不能当作未扣款。
     */
    String closeSettlement(Long userId, com.hbue.ordering.user.api.dto.BalanceCloseCommand command);


    /**
     * 查询本人余额与支付密码设置状态。
     *
     * @param userId 当前登录用户 ID
     * @return 余额视图对象
     * @throws com.hbue.ordering.common.core.exception.BusinessException 用户未登录或账户不可用时抛出
     */
    UserBalanceVO getMyBalance(Long userId);

    /**
     * 管理端按账号查询余额与支付密码设置状态（只读）。
     *
     * <p>与 {@link #getMyBalance(Long)} 的差别只有两点：账号由系统管理员指定而不是
     * 取自 JWT；封禁账号也允许查询（管理员排障时需要看到封禁账号的余额），
     * 只有已注销（逻辑删除）账号返回 404。本方法不写库、不记审计。</p>
     *
     * @param userId 目标账号内部主键
     * @return 余额与支付密码设置状态
     * @throws com.hbue.ordering.common.core.exception.BusinessException 账号不存在或已注销时抛出
     */
    com.hbue.ordering.user.vo.AdminUserBalanceVO getBalanceForAdmin(Long userId);

    /**
     * 管理端按账号分页查询余额流水（只读）。
     *
     * <p>账号由系统管理员指定；只排除已注销账号，封禁账号同样可查——核对退款、
     * 处理申诉时正需要看到封禁账号的完整流水。按 {@code record_id} 倒序游标翻页，
     * 避免翻页期间新增流水导致重复或漏项。不写库、不记审计。</p>
     *
     * @param userId   目标账号内部主键
     * @param type     变动类型过滤：RECHARGE / PAY / REFUND / WRITE_OFF，null 表示全部
     * @param beforeId 上一页最后一条流水 ID，null 表示第一页
     * @param limit    每页条数，1–50
     * @return 流水游标分页结果
     * @throws com.hbue.ordering.common.core.exception.BusinessException 账号不存在、参数无效时抛出
     */
    com.hbue.ordering.user.vo.AdminBalanceRecordPageVO getBalanceRecordsForAdmin(
            Long userId, String type, Long beforeId, int limit);

    /**
     * 按勾选账号导出余额流水（系统管理员）。
     *
     * <p>只导出管理员明确勾选的账号，不提供按筛选条件一次性导出全平台流水：
     * 流水是全体学生资金往来的明细，范围必须由人工逐个确认。账号信息、流水字段
     * 与按账号分页接口保持一致，封禁账号同样可导出；已注销账号视为不可解析，
     * 整份导出失败而不是少行。</p>
     *
     * <p>两个上限都在服务端固定：单次最多 200 个账号、流水总行数最多 5000 条。
     * 账号数超限按参数错误拒绝；行数超限返回 409，让管理员减少账号后重试，
     * 不截断文件。导出动作本身由控制器记审计。</p>
     *
     * @param operatorId 操作者用户 ID
     * @param userUuids  勾选账号的对外标识
     * @return 按勾选顺序、账号内按记账先后排列的流水行
     * @throws com.hbue.ordering.common.core.exception.BusinessException 操作者无效、参数非法、账号缺失、账号数超限或行数超限时抛出
     */
    java.util.List<com.hbue.ordering.user.vo.AdminLedgerExportRowVO> exportLedgerForAdmin(
            Long operatorId,
            java.util.List<String> userUuids);

    /**
     * 按业务单据扣减余额并幂等记账。
     *
     * <p>幂等由三重机制保证：调用前的流水存在性检查、{@code balance_records}
     * 唯一键冲突、以及条件扣款的受影响行数。同一业务单据重复提交只扣一次。</p>
     *
     * @param userId  用户 ID
     * @param command 余额扣款命令
     * @return 扣款结果
     * @throws com.hbue.ordering.common.core.exception.BusinessException 参数无效、支付密码错误、账户不可用或余额不足时抛出
     */
    UserBalanceDeductResultVO deduct(
            Long userId,
            UserBalanceDeductCommand command
    );
}
