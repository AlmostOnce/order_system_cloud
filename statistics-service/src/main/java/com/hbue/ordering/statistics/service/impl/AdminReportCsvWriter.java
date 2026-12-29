package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.statistics.vo.AdminSalesComparisonVO;
import com.hbue.ordering.statistics.vo.AdminSalesReportVO;
import com.hbue.ordering.statistics.vo.AdminSalesRestaurantVO;
import com.hbue.ordering.statistics.vo.AdminSalesWindowVO;
import com.hbue.ordering.statistics.vo.SalesTrendPointVO;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理端经营报表 CSV 生成器。
 *
 * <p>输出分为汇总区、档口明细区、趋势区三段，全部数值直接取服务端已聚合的报表对象，
 * 不在前端或导出环节重新统计；汇总区与档口明细区包含退款金额与净额，口径与页面一致
 * （销售额按首次支付时间、退款按退款完成时间、净额 = 销售额 − 退款金额）。文件以
 * UTF-8 BOM 开头，保证 Excel 直接打开中文不乱码；文本单元格统一做 CSV 转义与公式注入
 * 防护（以 {@code = + - @} 等开头时前置单引号），防止档口或食堂名称被表格软件当成公式执行。</p>
 *
 * <p>本类为无状态工具类，不访问数据库、不依赖 Spring 容器，便于单独验证转义与格式。</p>
 *
 * @author order-system
 * @date 2026-12-29
 */
public final class AdminReportCsvWriter {

    /**
     * 时间展示格式：到秒，与报表区间参数保持一致的可读性。
     */
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /**
     * 换行符固定为 CRLF，兼容 Excel 与主流表格软件。
     */
    private static final String CRLF = "\r\n";

    /**
     * 工具类不允许实例化。
     */
    private AdminReportCsvWriter() {
    }

    /**
     * 把经营报表转换为带 UTF-8 BOM 的 CSV 字节。
     *
     * @param report 经营报表；调用方保证非空
     * @return CSV 字节，首部含 BOM
     */
    public static byte[] write(AdminSalesReportVO report) {
        StringBuilder csv = new StringBuilder();
        // 汇总区：本期与各对比基期的标量指标。
        csv.append(cell("经营报表")).append(CRLF);
        csv.append(cell("口径")).append(',').append(cell("开始")).append(',')
                .append(cell("结束")).append(',').append(cell("订单数")).append(',')
                .append(cell("销售额")).append(',').append(cell("退款金额")).append(',')
                .append(cell("净额")).append(',').append(cell("客单价")).append(',')
                .append(cell("份数")).append(CRLF);
        appendSummaryRow(csv, "本期", report.from(), report.to(), report.orderCount(),
                report.grossAmount(), report.refundAmount(), report.netAmount(),
                report.averageOrderAmount(), report.paidQuantity());
        List<AdminSalesComparisonVO> comparisons = report.comparisons() == null
                ? List.of() : report.comparisons();
        for (AdminSalesComparisonVO comparison : comparisons) {
            appendSummaryRow(csv, compareLabel(comparison.label()), comparison.from(), comparison.to(),
                    comparison.orderCount(), comparison.grossAmount(), comparison.refundAmount(),
                    comparison.netAmount(), comparison.averageOrderAmount(), comparison.paidQuantity());
        }
        csv.append(CRLF);

        // 食堂名称映射：明细行只带 restaurantId，导出时补全名称便于阅读。
        Map<Long, String> restaurantNames = new HashMap<>();
        List<AdminSalesRestaurantVO> restaurants = report.restaurants() == null
                ? List.of() : report.restaurants();
        for (AdminSalesRestaurantVO restaurant : restaurants) {
            if (restaurant.restaurantId() != null && restaurant.restaurantName() != null) {
                restaurantNames.put(restaurant.restaurantId(), restaurant.restaurantName());
            }
        }

        // 档口明细区：按服务端返回顺序（销售额降序）输出。
        csv.append(cell("档口明细")).append(CRLF);
        csv.append(cell("档口ID")).append(',').append(cell("档口名称")).append(',')
                .append(cell("食堂ID")).append(',').append(cell("食堂名称")).append(',')
                .append(cell("订单数")).append(',').append(cell("销售额")).append(',')
                .append(cell("退款金额")).append(',').append(cell("净额")).append(',')
                .append(cell("份数")).append(',').append(cell("客单价")).append(CRLF);
        List<AdminSalesWindowVO> windows = report.windows() == null ? List.of() : report.windows();
        for (AdminSalesWindowVO window : windows) {
            BigDecimal amount = window.grossAmount() == null ? BigDecimal.ZERO : window.grossAmount();
            BigDecimal refund = window.refundAmount() == null ? BigDecimal.ZERO : window.refundAmount();
            csv.append(window.windowId() == null ? "" : String.valueOf(window.windowId())).append(',')
                    .append(cell(window.windowName())).append(',')
                    .append(window.restaurantId() == null ? "" : String.valueOf(window.restaurantId())).append(',')
                    .append(cell(window.restaurantId() == null ? null : restaurantNames.get(window.restaurantId()))).append(',')
                    .append(window.orderCount()).append(',')
                    .append(money(amount)).append(',')
                    .append(money(refund)).append(',')
                    .append(money(window.netAmount())).append(',')
                    .append(window.paidQuantity()).append(',')
                    .append(average(amount, window.orderCount())).append(CRLF);
        }
        csv.append(CRLF);

        // 趋势区：按服务端时间粒度输出，无成交时间点由前端补零，导出保持原始聚合点。
        csv.append(cell("趋势")).append(CRLF);
        csv.append(cell("时间")).append(',').append(cell("订单数")).append(',')
                .append(cell("销售额")).append(',').append(cell("份数")).append(CRLF);
        List<SalesTrendPointVO> trend = report.trend() == null ? List.of() : report.trend();
        for (SalesTrendPointVO point : trend) {
            csv.append(cell(point.period())).append(',')
                    .append(point.orderCount()).append(',')
                    .append(money(point.grossAmount())).append(',')
                    .append(point.paidQuantity()).append(CRLF);
        }
        return ("\uFEFF" + csv).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 追加一行汇总数据。
     *
     * @param csv       输出缓冲
     * @param label     口径名称
     * @param from      区间起点
     * @param to        区间终点
     * @param orderCount 订单数
     * @param grossAmount 销售额
     * @param refundAmount 退款金额
     * @param netAmount 净额（销售额 − 退款金额）
     * @param averageOrderAmount 客单价
     * @param paidQuantity 份数
     */
    private static void appendSummaryRow(StringBuilder csv, String label, LocalDateTime from, LocalDateTime to,
                                         long orderCount, BigDecimal grossAmount, BigDecimal refundAmount,
                                         BigDecimal netAmount, BigDecimal averageOrderAmount, long paidQuantity) {
        csv.append(cell(label)).append(',')
                .append(cell(formatDateTime(from))).append(',')
                .append(cell(formatDateTime(to))).append(',')
                .append(orderCount).append(',')
                .append(money(grossAmount)).append(',')
                .append(money(refundAmount)).append(',')
                .append(money(netAmount)).append(',')
                .append(money(averageOrderAmount)).append(',')
                .append(paidQuantity).append(CRLF);
    }

    /**
     * 对比口径转为中文列名。
     *
     * @param label 对比口径标识
     * @return 中文名称；未知标识原样输出
     */
    private static String compareLabel(String label) {
        if ("PREVIOUS".equals(label)) {
            return "环比";
        }
        if ("YEAR".equals(label)) {
            return "同比";
        }
        return label == null ? "" : label;
    }

    /**
     * 格式化日期时间；空值输出空串。
     *
     * @param value 日期时间
     * @return 可读时间文本
     */
    private static String formatDateTime(LocalDateTime value) {
        return value == null ? "" : DATE_TIME.format(value);
    }

    /**
     * 金额固定两位小数；空值按 0.00 输出，避免 Excel 把空单元格当缺失。
     *
     * @param amount 金额
     * @return 两位小数字符串
     */
    private static String money(BigDecimal amount) {
        BigDecimal safe = amount == null ? BigDecimal.ZERO : amount;
        return safe.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    /**
     * 计算档口客单价，口径与报表服务一致：金额除以订单数，无订单返回 0.00。
     *
     * @param amount 金额
     * @param orders 订单数
     * @return 两位小数字符串
     */
    private static String average(BigDecimal amount, long orders) {
        if (orders <= 0) {
            return "0.00";
        }
        BigDecimal safe = amount == null ? BigDecimal.ZERO : amount;
        return safe.divide(BigDecimal.valueOf(orders), 2, RoundingMode.HALF_UP).toPlainString();
    }

    /**
     * CSV 单元格转义与公式注入防护。
     *
     * <p>含逗号、引号或换行的文本用双引号包裹并转义内部引号；以 {@code = + - @}、
     * 制表符或回车开头的文本前置单引号，防止表格软件把它当公式执行。</p>
     *
     * @param raw 原始文本
     * @return 可直接拼入 CSV 的单元格文本
     */
    static String cell(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw;
        if (!value.isEmpty()) {
            char first = value.charAt(0);
            if (first == '=' || first == '+' || first == '-' || first == '@'
                    || first == '\t' || first == '\r') {
                value = "'" + value;
            }
        }
        if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }
}
