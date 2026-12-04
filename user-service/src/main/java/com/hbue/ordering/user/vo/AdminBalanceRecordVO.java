package com.hbue.ordering.user.vo;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 管理端按账号查看的一条余额流水。
 *
 * <p>与本人可见的 {@link BalanceRecordVO} 分开声明：管理端需要同时看到
 * {@code bizType}（业务类型，如 PAYMENT、MOCK_RECHARGE）与
 * {@code originalBizRef}（退款对应的原支付单号），否则只看到一串
 * 单号无法判断这笔钱从哪来、退到哪去。金额始终为正数，收/支方向由
 * {@code changeType} 决定（RECHARGE/REFUND 为入账，PAY/WRITE_OFF 为出账）。</p>
 *
 * @param recordId      流水主键，按倒序游标翻页
 * @param changeType    变动类型：RECHARGE / PAY / REFUND / WRITE_OFF
 * @param amount        变动金额（正数）
 * @param balanceAfter  变动后余额
 * @param bizType       业务类型：MOCK_RECHARGE / PAYMENT / PAYMENT_REFUND / ACCOUNT_DELETION
 * @param bizRef        业务单据引用
 * @param originalBizRef 退款对应的原支付单号；非退款流水为空
 * @param remark        记账备注
 * @param createdAt     记账时间
 * @author order-system
 * @date 2026-12-04
 */
public record AdminBalanceRecordVO(
        Long recordId,
        String changeType,
        BigDecimal amount,
        BigDecimal balanceAfter,
        String bizType,
        String bizRef,
        String originalBizRef,
        String remark,
        LocalDateTime createdAt
) {
}
