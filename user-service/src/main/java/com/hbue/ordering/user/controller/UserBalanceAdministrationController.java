package com.hbue.ordering.user.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.user.service.UserBalanceService;
import com.hbue.ordering.user.service.UserService;
import com.hbue.ordering.user.vo.AdminBalanceRecordPageVO;
import com.hbue.ordering.user.vo.AdminUserBalanceVO;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端账号余额查询接口。
 *
 * <p>只读、按单个账号查询：由系统管理员在账号页对具体账号发起，用于处理申诉、
 * 退款核对与「为什么不能用余额」这类排障。余额之外还提供该账号的完整余额流水
 * （充值、消费、退款、注销清零），否则只有一个余额数字无法解释钱是怎么进出的。
 * 刻意不提供列表批量返回余额或全平台流水检索的能力，避免把账号目录变相变成
 * 全体学生资金数据的盘点入口。</p>
 *
 * <p>权限边界：仅 {@code SYSTEM_ADMIN}；只返回流水字段，不返回支付密码哈希或
 * 任何凭据。账号归属由服务端按 {@code userUuid} 解析，前端不能直接传内部主键。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@RestController
@RequestMapping("/users/admin/accounts")
@PreAuthorize("hasRole('SYSTEM_ADMIN')")
@Tag(name = "账号余额查询")
public class UserBalanceAdministrationController {

    private final UserService userService;
    private final UserBalanceService userBalanceService;

    public UserBalanceAdministrationController(UserService userService,
                                               UserBalanceService userBalanceService) {
        this.userService = userService;
        this.userBalanceService = userBalanceService;
    }

    /**
     * 查询指定账号的余额与支付密码设置状态。
     *
     * @param userUuid 目标账号对外标识
     * @return 余额与支付密码设置状态
     */
    @GetMapping("/{userUuid}/balance")
    public ApiResponse<AdminUserBalanceVO> balance(@PathVariable("userUuid") String userUuid) {
        Long userId = userService.resolvePublicUserId(userUuid);
        return ApiResponse.success(userBalanceService.getBalanceForAdmin(userId));
    }

    /**
     * 分页查询指定账号的余额流水。
     *
     * <p>只按单个账号读取，不提供全平台流水检索：核对退款与申诉需要看的是
     * 「这个人的钱怎么进出的」，而不是拉取所有人的资金往来。游标为上一页最后一条
     * 流水的 {@code recordId}，避免翻页期间新增记录造成重复或漏项。</p>
     *
     * @param userUuid 目标账号对外标识
     * @param type     变动类型过滤：RECHARGE / PAY / REFUND / WRITE_OFF，缺省为全部
     * @param beforeId 上一页最后一条流水 ID，缺省为第一页
     * @param limit    每页条数，默认 20，最大 50
     * @return 流水游标分页结果
     */
    @GetMapping("/{userUuid}/balance/records")
    public ApiResponse<AdminBalanceRecordPageVO> balanceRecords(
            @PathVariable("userUuid") String userUuid,
            @RequestParam(name = "type", required = false) String type,
            @RequestParam(name = "beforeId", required = false) Long beforeId,
            @RequestParam(name = "limit", defaultValue = "20") int limit
    ) {
        Long userId = userService.resolvePublicUserId(userUuid);
        return ApiResponse.success(
                userBalanceService.getBalanceRecordsForAdmin(userId, type, beforeId, limit)
        );
    }
}
