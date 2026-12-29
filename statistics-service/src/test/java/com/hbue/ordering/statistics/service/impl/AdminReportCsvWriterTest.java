package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.statistics.vo.AdminSalesReportVO;
import com.hbue.ordering.statistics.vo.AdminSalesRestaurantVO;
import com.hbue.ordering.statistics.vo.AdminSalesWindowVO;
import com.hbue.ordering.statistics.vo.SalesTrendPointVO;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 经营报表 CSV 生成的单元测试。
 *
 * <p>验证 UTF-8 BOM、表头与分段结构、金额两位小数、档口食堂名称补全，以及逗号/引号/
 * 公式前缀的转义规则；不启动 Spring 容器，不连接数据库。</p>
 *
 * @author order-system
 * @date 2026-12-29
 */
class AdminReportCsvWriterTest {

    /**
     * 单元格转义：含逗号与引号时加引号并双写引号，公式前缀前加单引号。
     */
    @Test
    void shouldEscapeCsvCellsAndGuardFormulas() {
        assertEquals("plain", AdminReportCsvWriter.cell("plain"));
        assertEquals("\"a,b\"", AdminReportCsvWriter.cell("a,b"));
        assertEquals("\"say \"\"hi\"\"\"", AdminReportCsvWriter.cell("say \"hi\""));
        assertEquals("'=SUM(A1:A2)", AdminReportCsvWriter.cell("=SUM(A1:A2)"));
        assertEquals("'+1", AdminReportCsvWriter.cell("+1"));
        assertEquals("'-1", AdminReportCsvWriter.cell("-1"));
        assertEquals("'@cmd", AdminReportCsvWriter.cell("@cmd"));
        assertEquals("", AdminReportCsvWriter.cell(null));
    }

    /**
     * 完整报表输出：BOM 开头、包含汇总/档口/趋势三段、金额固定两位小数并补全食堂名称。
     */
    @Test
    void shouldWriteReportWithBomAndSections() {
        LocalDateTime from = LocalDateTime.of(2026, 12, 1, 0, 0);
        LocalDateTime to = LocalDateTime.of(2026, 12, 2, 0, 0);
        AdminSalesReportVO report = new AdminSalesReportVO(from, to, null, 3L,
                new BigDecimal("36.00"), new BigDecimal("12.00"), 5L,
                List.of(new AdminSalesWindowVO(9L, 1L, "一食堂·家常菜", 3L,
                        new BigDecimal("36.00"), 5L, new BigDecimal("6.00"), new BigDecimal("30.00"))),
                List.of(new AdminSalesRestaurantVO(1L, "一食堂", 3L, new BigDecimal("36.00"),
                        new BigDecimal("12.00"), 5L, new BigDecimal("6.00"), new BigDecimal("30.00"))),
                List.of(new SalesTrendPointVO("2026-12-01", new BigDecimal("36.00"), 3L, 5L)),
                List.of(),
                new BigDecimal("6.00"), 1L, new BigDecimal("30.00"));

        byte[] bytes = AdminReportCsvWriter.write(report);
        // UTF-8 BOM 为 EF BB BF。
        assertEquals((byte) 0xEF, bytes[0]);
        assertEquals((byte) 0xBB, bytes[1]);
        assertEquals((byte) 0xBF, bytes[2]);

        String csv = new String(bytes, StandardCharsets.UTF_8);
        assertTrue(csv.contains("经营报表\r\n"));
        // 汇总区包含退款金额与净额两列（P2）。
        assertTrue(csv.contains("口径,开始,结束,订单数,销售额,退款金额,净额,客单价,份数\r\n"));
        assertTrue(csv.contains("本期,2026-12-01 00:00:00,2026-12-02 00:00:00,3,36.00,6.00,30.00,12.00,5\r\n"));
        assertTrue(csv.contains("档口明细\r\n"));
        assertTrue(csv.contains("9,一食堂·家常菜,1,一食堂,3,36.00,6.00,30.00,5,12.00\r\n"));
        assertTrue(csv.contains("趋势\r\n"));
        assertTrue(csv.contains("2026-12-01,3,36.00,5\r\n"));
    }

    /**
     * 无订单档口客单价按 0.00 输出，不产生除零异常。
     */
    @Test
    void shouldWriteZeroAverageForEmptyWindow() {
        LocalDateTime from = LocalDateTime.of(2026, 12, 1, 0, 0);
        LocalDateTime to = LocalDateTime.of(2026, 12, 2, 0, 0);
        AdminSalesReportVO report = new AdminSalesReportVO(from, to, null, 0L,
                BigDecimal.ZERO, BigDecimal.ZERO, 0L,
                List.of(new AdminSalesWindowVO(9L, null, null, 0L, BigDecimal.ZERO, 0L,
                        BigDecimal.ZERO, BigDecimal.ZERO)),
                List.of(), List.of(), List.of(), BigDecimal.ZERO, 0L, BigDecimal.ZERO);

        String csv = new String(AdminReportCsvWriter.write(report), StandardCharsets.UTF_8);
        assertTrue(csv.contains("9,,,,0,0.00,0.00,0.00,0,0.00\r\n"));
        assertFalse(csv.contains("NaN"));
    }

    /**
     * 跨期退款导致净额为负时按原值输出（如 -5.00），不截断也不报错。
     */
    @Test
    void shouldWriteNegativeNetAmountForCrossPeriodRefund() {
        LocalDateTime from = LocalDateTime.of(2026, 12, 1, 0, 0);
        LocalDateTime to = LocalDateTime.of(2026, 12, 2, 0, 0);
        AdminSalesReportVO report = new AdminSalesReportVO(from, to, null, 1L,
                new BigDecimal("10.00"), new BigDecimal("10.00"), 1L,
                List.of(new AdminSalesWindowVO(9L, null, null, 1L, new BigDecimal("10.00"), 1L,
                        new BigDecimal("15.00"), new BigDecimal("-5.00"))),
                List.of(), List.of(), List.of(), new BigDecimal("15.00"), 1L, new BigDecimal("-5.00"));

        String csv = new String(AdminReportCsvWriter.write(report), StandardCharsets.UTF_8);
        assertTrue(csv.contains("本期,2026-12-01 00:00:00,2026-12-02 00:00:00,1,10.00,15.00,-5.00,10.00,1\r\n"));
        assertTrue(csv.contains("9,,,,1,10.00,15.00,-5.00,1,10.00\r\n"));
    }
}
