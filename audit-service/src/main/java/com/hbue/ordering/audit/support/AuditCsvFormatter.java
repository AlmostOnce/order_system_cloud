package com.hbue.ordering.audit.support;

import com.hbue.ordering.audit.vo.AuditLogVO;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 审计流水 CSV 格式化。
 *
 * <p>只负责把展示对象拼成 CSV 字节，不做查询、不做权限判断：数据范围与脱敏已在
 * Service 层完成，这里再处理一次字段转义，避免快照里的逗号、引号把列冲乱。</p>
 *
 * <p>输出带 UTF-8 BOM：Excel 在 Windows 上默认按本地代码页打开 CSV，没有 BOM 会把
 * 中文显示成乱码。换行统一用 CRLF，兼容 Excel 与常见表格工具。</p>
 *
 * <p>快照中的换行被替换为空格：一条审计必须占一行，否则表格会出现错位行。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
public final class AuditCsvFormatter {

    /**
     * UTF-8 BOM，供 Excel 正确识别编码。
     */
    private static final String BOM = "\uFEFF";

    /**
     * CSV 行结束符。
     */
    private static final String LINE_END = "\r\n";

    /**
     * 表头。列顺序与页面展示一致，便于人工对照。
     */
    private static final String HEADER =
            "发生时间,操作者ID,角色,服务,动作,目标类型,目标标识,结果,错误码,请求ID,来源IP,客户端,变更前,变更后";

    /**
     * 工具类不允许实例化。
     */
    private AuditCsvFormatter() {
    }

    /**
     * 把审计流水格式化为 CSV 字节。
     *
     * @param rows 审计流水，可为空
     * @return 带 BOM 的 UTF-8 CSV 字节
     */
    public static byte[] toCsv(List<AuditLogVO> rows) {
        StringBuilder builder = new StringBuilder(BOM).append(HEADER).append(LINE_END);
        if (rows != null) {
            for (AuditLogVO row : rows) {
                appendRow(builder, row);
            }
        }
        return builder.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 追加一行。
     *
     * @param builder 输出缓冲
     * @param row     审计流水
     */
    private static void appendRow(StringBuilder builder, AuditLogVO row) {
        builder.append(cell(row.occurredAt() == null ? null : row.occurredAt().toString())).append(',')
                .append(cell(row.actorUserId())).append(',')
                .append(cell(row.actorRole())).append(',')
                .append(cell(row.serviceName())).append(',')
                .append(cell(row.action())).append(',')
                .append(cell(row.targetType())).append(',')
                .append(cell(row.targetId())).append(',')
                .append(cell(row.outcome())).append(',')
                .append(cell(row.errorCode())).append(',')
                .append(cell(row.requestId())).append(',')
                .append(cell(row.clientIp())).append(',')
                .append(cell(row.userAgent())).append(',')
                .append(cell(row.beforeState())).append(',')
                .append(cell(row.afterState())).append(LINE_END);
    }

    /**
     * 把单个值转成 CSV 单元格。
     *
     * <p>一律加双引号并转义内部引号，不对「看起来不需要引号」的值做特殊判断：
     * 少一次分支，就少一次因快照内容变化而漏转义的机会。</p>
     *
     * @param value 原始值
     * @return 转义后的单元格
     */
    private static String cell(Object value) {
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
