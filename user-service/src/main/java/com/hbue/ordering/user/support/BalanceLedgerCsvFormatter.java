package com.hbue.ordering.user.support;

import com.hbue.ordering.user.vo.AdminLedgerExportRowVO;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 余额流水 CSV 导出格式化。
 *
 * <p>只负责把已组装的流水行拼成 CSV 字节，不做查询、权限判断与条数上限：账号范围
 * 与导出上限都在业务层完成。单元格转义复用 {@link AccountCsvFormatter#cell(Object)}，
 * 与账号导出保持同一套引号规则。</p>
 *
 * <p>输出带 UTF-8 BOM、行尾使用 CRLF，原因与账号导出相同：Excel 在 Windows 上
 * 没有 BOM 会把中文显示成乱码。同一账号的多条流水按记账先后排列，便于财务对账。
 * 变动类型转为中文标签，未知类型原样输出，避免吞掉异常数据。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
public final class BalanceLedgerCsvFormatter {

    /**
     * UTF-8 BOM，供 Excel 正确识别编码。
     */
    private static final String BOM = "\uFEFF";

    /**
     * CSV 行结束符。
     */
    private static final String LINE_END = "\r\n";

    /**
     * 表头。
     *
     * <p>账号列放前面，同一账号的流水在文件里连续成块；金额与变动后余额保留原始
     * 小数位，便于直接核对，不做四舍五入或单位换算。</p>
     */
    private static final String HEADER =
            "用户号,用户名,变动类型,金额,变动后余额,业务类型,业务单据号,原支付单号,备注,记账时间";

    /**
     * 工具类不允许实例化。
     */
    private BalanceLedgerCsvFormatter() {
    }

    /**
     * 把流水行格式化为 CSV 字节。
     *
     * @param rows 已按账号与记账时间排好序的流水行，可为空
     * @return 带 BOM 的 UTF-8 CSV 字节
     */
    public static byte[] toCsv(List<AdminLedgerExportRowVO> rows) {
        StringBuilder builder = new StringBuilder(BOM).append(HEADER).append(LINE_END);
        if (rows != null) {
            for (AdminLedgerExportRowVO row : rows) {
                appendRow(builder, row);
            }
        }
        return builder.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 追加一行流水数据。
     *
     * @param builder 输出缓冲
     * @param row     流水导出行
     */
    private static void appendRow(StringBuilder builder, AdminLedgerExportRowVO row) {
        builder.append(AccountCsvFormatter.cell(row.userNo())).append(',')
                .append(AccountCsvFormatter.cell(row.username())).append(',')
                .append(AccountCsvFormatter.cell(changeTypeLabel(row.changeType()))).append(',')
                .append(AccountCsvFormatter.cell(
                        row.amount() == null ? null : row.amount().toPlainString())).append(',')
                .append(AccountCsvFormatter.cell(
                        row.balanceAfter() == null ? null : row.balanceAfter().toPlainString())).append(',')
                .append(AccountCsvFormatter.cell(row.bizType())).append(',')
                .append(AccountCsvFormatter.cell(row.bizRef())).append(',')
                .append(AccountCsvFormatter.cell(row.originalBizRef())).append(',')
                .append(AccountCsvFormatter.cell(row.remark())).append(',')
                .append(AccountCsvFormatter.cell(
                        row.createdAt() == null ? null : row.createdAt().toString()))
                .append(LINE_END);
    }

    /**
     * 把变动类型转成中文标签；未知值原样输出，避免吞掉异常数据。
     *
     * @param changeType 变动类型编码
     * @return 中文标签或原编码
     */
    private static String changeTypeLabel(String changeType) {
        if (changeType == null) {
            return "";
        }
        return switch (changeType) {
            case "RECHARGE" -> "充值";
            case "PAY" -> "消费";
            case "REFUND" -> "退款";
            case "WRITE_OFF" -> "注销清零";
            default -> changeType;
        };
    }
}
