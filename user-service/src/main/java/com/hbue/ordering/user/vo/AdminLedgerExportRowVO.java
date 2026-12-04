package com.hbue.ordering.user.vo;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 余额流水导出的一行。
 *
 * <p>把账号身份与单条流水放在同一行，导出文件才能在不回查系统的情况下读懂
 * 「哪个人、哪笔钱、什么时候、因为什么业务发生」。账号列只带对外可核对的
 * {@code userNo}、{@code username} 与 {@code userUuid}，不包含邮箱、余额总额
 * 或任何凭据；金额方向仍由 {@code changeType} 表达。</p>
 *
 * <p>本对象只用于服务端拼装 CSV，不直接作为接口 JSON 返回，因此字段口径可以与
 * {@link AdminBalanceRecordVO} 保持一致而不影响分页接口。</p>
 *
 * @param userUuid      账号对外标识，便于与其它系统核对
 * @param userNo        永久用户号
 * @param username      用户名
 * @param recordId      流水主键，按账号内时间顺序导出时用于稳定排序
 * @param changeType    变动类型：RECHARGE / PAY / REFUND / WRITE_OFF
 * @param amount        变动金额（正数）
 * @param balanceAfter  变动后余额
 * @param bizType       业务类型
 * @param bizRef        业务单据引用
 * @param originalBizRef 退款对应的原支付单号；非退款流水为空
 * @param remark        记账备注
 * @param createdAt     记账时间
 * @author order-system
 * @date 2026-12-04
 */
public record AdminLedgerExportRowVO(
        String userUuid,
        String userNo,
        String username,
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
