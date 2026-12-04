package com.hbue.ordering.user.support;

import com.hbue.ordering.user.vo.AdminUserSummaryVO;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 账号目录 CSV 导出格式化。
 *
 * <p>只负责把已脱敏的账号摘要拼成 CSV 字节，不做查询与权限判断：数据范围、
 * 脱敏与条数上限都已在服务层完成。这里再统一加引号转义，避免用户名或邮箱里的
 * 逗号、引号把列冲乱。</p>
 *
 * <p>输出带 UTF-8 BOM、行尾使用 CRLF：Excel 在 Windows 上默认按本地代码页打开
 * CSV，没有 BOM 会把中文显示成乱码。列顺序与账号页展示一致，导出文件本身也用作
 * 批量导入的模板，导入端按表头识别列，不依赖固定列序。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
public final class AccountCsvFormatter {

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
     * <p>前三列用于人工核对与导入匹配；导入只强制要求「用户号」与「角色编码/状态」
     * 其中之一。状态使用中文值，方便管理员直接编辑后再导入。</p>
     */
    private static final String HEADER =
            "用户号,用户名,邮箱,角色编码,状态,封禁截止时间,邮箱已验证,注册时间";

    /**
     * 工具类不允许实例化。
     */
    private AccountCsvFormatter() {
    }

    /**
     * 把账号摘要格式化为 CSV 字节。
     *
     * @param rows 脱敏账号摘要，可为空
     * @return 带 BOM 的 UTF-8 CSV 字节
     */
    public static byte[] toCsv(List<AdminUserSummaryVO> rows) {
        StringBuilder builder = new StringBuilder(BOM).append(HEADER).append(LINE_END);
        if (rows != null) {
            for (AdminUserSummaryVO row : rows) {
                appendRow(builder, row);
            }
        }
        return builder.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 追加一行账号数据。
     *
     * @param builder 输出缓冲
     * @param row     账号摘要
     */
    private static void appendRow(StringBuilder builder, AdminUserSummaryVO row) {
        builder.append(cell(row.userNo())).append(',')
                .append(cell(row.username())).append(',')
                .append(cell(row.email())).append(',')
                .append(cell(row.roleCode())).append(',')
                .append(cell(statusLabel(row.status()))).append(',')
                .append(cell(row.bannedUntil() == null ? null : row.bannedUntil().toString())).append(',')
                .append(cell(row.emailVerified() ? "是" : "否")).append(',')
                .append(cell(row.createdAt() == null ? null : row.createdAt().toString()))
                .append(LINE_END);
    }

    /**
     * 把状态码转成中文标签；未知值原样输出，避免吞掉异常数据。
     *
     * @param status 状态码
     * @return 中文标签
     */
    private static String statusLabel(Integer status) {
        if (status == null) {
            return "";
        }
        if (status == 1) {
            return "启用";
        }
        if (status == 0) {
            return "封禁";
        }
        return String.valueOf(status);
    }

    /**
     * 把单个值转成 CSV 单元格。
     *
     * <p>一律加双引号并转义内部引号，不对「看起来不需要引号」的值做特殊判断：
     * 少一次分支，就少一次因用户名变化而漏转义的机会。换行替换为空格，
     * 保证一条账号只占一行。</p>
     *
     * <p>包内可见：流水导出格式化器复用同一套转义规则，避免两种导出对同一用户名
     * 给出不同的引号处理。</p>
     *
     * @param value 原始值
     * @return 转义后的单元格
     */
    static String cell(Object value) {
        if (value == null) {
            return "";
        }
        String text = String.valueOf(value)
                .replace("\r\n", " ")
                .replace('\r', ' ')
                .replace('\n', ' ');
        return '"' + text.replace("\"", "\"\"") + '"';
    }
}
