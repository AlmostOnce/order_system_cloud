package com.hbue.ordering.user.support;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.role.RoleCode;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 账号批量导入 CSV 解析。
 *
 * <p>只做文本到行的转换与字段级校验，不查库、不判断账号状态：账号匹配、权限与
 * 最后一个管理员保护都由 Service 完成。解析阶段能发现的错误（表头缺失、行数超限、
 * 角色编码非法、封禁时间格式错误）直接按 400 拒绝整份文件；行内字段错误则记录在
 * 该行上，让管理员一次看到所有问题，而不是改一行报一次。</p>
 *
 * <p>CSV 解析支持双引号包裹与 {@code ""} 转义，能识别 UTF-8 BOM，兼容 CRLF、LF 与
 * 单个 CR 换行。表头按名称识别列，不依赖固定列序，因此导出的账号清单可以直接改完
 * 再导入，管理员增删无关列也不影响解析。导入只更新已有账号的角色与状态，不创建账号。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
public final class AccountImportCsv {

    /**
     * 单次导入的最大数据行数（不含表头）。
     *
     * <p>与导出上限同一思路：批量写操作必须给管理员一个明确、可预期的规模边界。
     * 超过上限按 400 拒绝整份文件，不做静默截断——少改几行比改错更难发现。</p>
     */
    public static final int MAX_ROWS = 500;

    /**
     * 标识列长度上限：邮箱最长 254，用户名 64，用户号 10，取最大者兜底。
     */
    private static final int MAX_IDENTIFIER_LENGTH = 254;

    /**
     * 空格分隔的日期时间格式（秒级）。
     */
    private static final DateTimeFormatter SPACE_SECONDS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /**
     * 空格分隔的日期时间格式（分钟级）。
     */
    private static final DateTimeFormatter SPACE_MINUTES =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /**
     * 斜杠分隔的日期时间格式（Excel 中文环境常见，月和日不补零）。
     */
    private static final DateTimeFormatter SLASH_SECONDS =
            DateTimeFormatter.ofPattern("yyyy/M/d H:mm:ss");

    /**
     * 斜杠分隔的日期时间格式（分钟级）。
     */
    private static final DateTimeFormatter SLASH_MINUTES =
            DateTimeFormatter.ofPattern("yyyy/M/d H:mm");

    /**
     * 仅日期的格式（短横线）。
     */
    private static final DateTimeFormatter DATE_DASH = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    /**
     * 仅日期的格式（斜杠）。
     */
    private static final DateTimeFormatter DATE_SLASH = DateTimeFormatter.ofPattern("yyyy/M/d");

    /**
     * 表头识别：标识列可用的名称（已统一小写并去空白）。
     */
    private static final Set<String> IDENTIFIER_HEADERS = Set.of(
            "用户号", "用户编号", "账号", "账号标识", "identifier",
            "userno", "user_no", "userid", "user_id"
    );

    /**
     * 表头识别：角色列可用的名称。
     */
    private static final Set<String> ROLE_HEADERS = Set.of(
            "角色编码", "角色", "rolecode", "role_code", "role"
    );

    /**
     * 表头识别：状态列可用的名称。
     */
    private static final Set<String> STATUS_HEADERS = Set.of(
            "状态", "账号状态", "status"
    );

    /**
     * 表头识别：封禁截止时间列可用的名称。
     */
    private static final Set<String> BANNED_UNTIL_HEADERS = Set.of(
            "封禁截止时间", "封禁到期时间", "封禁时间", "banneduntil", "banned_until"
    );

    /**
     * 工具类不允许实例化。
     */
    private AccountImportCsv() {
    }

    /**
     * 解析导入 CSV。
     *
     * @param csv 前端读取并解码后的 CSV 文本
     * @return 按文件顺序排列的数据行
     * @throws BusinessException 表头缺失或重复、行数超限、文件为空时抛出 400
     */
    public static List<Row> parse(String csv) {
        String text = csv == null ? "" : csv;
        // BOM 是字节序标记，不是表头内容；不剥离会让「用户号」识别失败。
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        List<List<String>> records = splitRecords(text);
        if (records.isEmpty()) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "CSV 文件为空");
        }

        List<String> header = records.get(0);
        Map<String, Integer> columns = resolveColumns(header);

        // 只有表头没有数据行：视为空文件，避免「导入成功 0 行」造成误解。
        List<List<String>> dataRecords = new ArrayList<>();
        for (int index = 1; index < records.size(); index += 1) {
            List<String> record = records.get(index);
            if (isBlankRecord(record)) {
                continue;
            }
            dataRecords.add(record);
        }
        if (dataRecords.isEmpty()) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "CSV 中没有可导入的数据行"
            );
        }
        if (dataRecords.size() > MAX_ROWS) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "单次最多导入 " + MAX_ROWS + " 行，当前 " + dataRecords.size() + " 行"
            );
        }

        Integer identifierColumn = columns.get("identifier");
        Integer roleColumn = columns.get("role");
        Integer statusColumn = columns.get("status");
        Integer bannedUntilColumn = columns.get("bannedUntil");

        List<Row> rows = new ArrayList<>(dataRecords.size());
        // 文件内重复标识会指向同一账号，后一行直接判错，避免两行互相覆盖。
        Set<String> seenIdentifiers = new HashSet<>();
        for (int index = 0; index < dataRecords.size(); index += 1) {
            // 行号按记录序号给出（表头是第 1 行），与 Excel 中普通单行记录一致。
            int line = index + 2;
            List<String> record = dataRecords.get(index);
            rows.add(parseRow(
                    line,
                    record,
                    identifierColumn,
                    roleColumn,
                    statusColumn,
                    bannedUntilColumn,
                    seenIdentifiers
            ));
        }
        return rows;
    }

    /**
     * 解析单个数据行并做字段级校验。
     *
     * @param line                CSV 行号
     * @param record              当前记录的单元格
     * @param identifierColumn    标识列下标
     * @param roleColumn          角色列下标，可为 null
     * @param statusColumn        状态列下标，可为 null
     * @param bannedUntilColumn   封禁截止时间列下标，可为 null
     * @param seenIdentifiers     文件内已出现的标识
     * @return 解析后的行
     */
    private static Row parseRow(
            int line,
            List<String> record,
            int identifierColumn,
            Integer roleColumn,
            Integer statusColumn,
            Integer bannedUntilColumn,
            Set<String> seenIdentifiers
    ) {
        List<String> errors = new ArrayList<>();
        String identifier = cell(record, identifierColumn);
        if (identifier == null) {
            errors.add("用户号不能为空");
        } else if (identifier.length() > MAX_IDENTIFIER_LENGTH) {
            errors.add("用户号过长");
        } else if (!seenIdentifiers.add(identifier)) {
            errors.add("文件内用户号重复，本行未执行");
        }

        String roleCode = null;
        String rawRole = roleColumn == null ? null : cell(record, roleColumn);
        if (rawRole != null) {
            RoleCode role = RoleCode.findByCode(rawRole);
            if (role == null) {
                errors.add("角色编码不合法：" + rawRole);
            } else {
                roleCode = role.getCode();
            }
        }

        Integer status = null;
        String rawStatus = statusColumn == null ? null : cell(record, statusColumn);
        if (rawStatus != null) {
            status = parseStatus(rawStatus);
            if (status == null) {
                errors.add("状态只能是「启用」「封禁」或 1、0");
            }
        }

        LocalDateTime bannedUntil = null;
        String rawBannedUntil = bannedUntilColumn == null ? null : cell(record, bannedUntilColumn);
        if (rawBannedUntil != null) {
            bannedUntil = parseDateTime(rawBannedUntil);
            if (bannedUntil == null) {
                errors.add("封禁截止时间格式无法识别：" + rawBannedUntil);
            }
        }

        // 跨字段规则：截止时间只属于封禁语义；解封/无状态时携带时间必然是用错了模板。
        // 置空避免把无效时间继续带到后续的「是否晚于当前时间」判断里造成重复报错。
        if (bannedUntil != null && !Integer.valueOf(0).equals(status)) {
            errors.add("只有封禁状态可以填写封禁截止时间");
            bannedUntil = null;
        }
        if (bannedUntil != null && !bannedUntil.isAfter(LocalDateTime.now())) {
            errors.add("封禁截止时间必须晚于当前时间");
        }
        // 角色变更要求账号处于启用状态；同一行既封禁又改角色无法同时成立，
        // 在这里拒绝整行，避免「状态改了、角色没改」的半执行结果。
        if (roleCode != null && Integer.valueOf(0).equals(status)) {
            errors.add("封禁账号不能同时修改角色，请拆成两行或先改角色");
        }

        return new Row(line, identifier, roleCode, status, bannedUntil, List.copyOf(errors));
    }

    /**
     * 解析状态列。
     *
     * @param raw 原始文本
     * @return 1 启用、0 封禁；无法识别返回 null
     */
    private static Integer parseStatus(String raw) {
        String normalized = raw.toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "启用", "正常", "1" -> 1;
            case "封禁", "禁用", "0" -> 0;
            default -> null;
        };
    }

    /**
     * 解析封禁截止时间。
     *
     * <p>接受导出文件中的 ISO 格式（{@code 2026-12-08T00:00}），也接受 Excel 常见的
     * 空格分隔与斜杠分隔格式。仅给日期时按当天 23:59:59 处理，与「封禁到某天为止」
     * 的直觉一致；不按当天零点处理，否则管理员会得到一整天的空档。</p>
     *
     * @param raw 原始文本
     * @return 解析后的时间；无法识别返回 null
     */
    private static LocalDateTime parseDateTime(String raw) {
        try {
            return LocalDateTime.parse(raw);
        } catch (DateTimeParseException ignored) {
            // 继续尝试其他格式。
        }
        DateTimeFormatter[] dateTimeFormats = {
                SPACE_SECONDS, SPACE_MINUTES, SLASH_SECONDS, SLASH_MINUTES
        };
        for (DateTimeFormatter formatter : dateTimeFormats) {
            try {
                return LocalDateTime.parse(raw, formatter);
            } catch (DateTimeParseException ignored) {
                // 继续尝试其他格式。
            }
        }
        for (DateTimeFormatter formatter : new DateTimeFormatter[]{DATE_DASH, DATE_SLASH}) {
            try {
                return LocalDate.parse(raw, formatter).atTime(23, 59, 59);
            } catch (DateTimeParseException ignored) {
                // 继续尝试其他格式。
            }
        }
        return null;
    }

    /**
     * 识别表头列下标。
     *
     * @param header 表头单元格
     * @return 列名到下标；必含 identifier，role/status 至少包含一个
     * @throws BusinessException 表头缺失或重复时抛出 400
     */
    private static Map<String, Integer> resolveColumns(List<String> header) {
        Map<String, Integer> columns = new HashMap<>();
        for (int index = 0; index < header.size(); index += 1) {
            String key = normalizeHeader(header.get(index));
            if (key.isEmpty()) {
                continue;
            }
            String column = columnOf(key);
            if (column == null) {
                continue;
            }
            if (columns.putIfAbsent(column, index) != null) {
                throw new BusinessException(
                        CommonErrorCode.BAD_REQUEST,
                        "表头「" + header.get(index).trim() + "」重复出现"
                );
            }
        }
        if (!columns.containsKey("identifier")) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "CSV 缺少「用户号」列"
            );
        }
        if (!columns.containsKey("role") && !columns.containsKey("status")) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "CSV 需包含「角色编码」或「状态」列"
            );
        }
        return columns;
    }

    /**
     * 把表头文本映射为内部列名。
     *
     * @param key 规范化后的表头
     * @return 内部列名；未知表头返回 null（允许存在备注等无关列）
     */
    private static String columnOf(String key) {
        if (IDENTIFIER_HEADERS.contains(key)) {
            return "identifier";
        }
        if (ROLE_HEADERS.contains(key)) {
            return "role";
        }
        if (STATUS_HEADERS.contains(key)) {
            return "status";
        }
        if (BANNED_UNTIL_HEADERS.contains(key)) {
            return "bannedUntil";
        }
        return null;
    }

    /**
     * 规范化表头：去掉所有空白并转小写，兼容中英文与多余空格。
     *
     * @param value 原始表头
     * @return 规范化后的表头
     */
    private static String normalizeHeader(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\uFEFF", "")
                .replaceAll("\\s+", "")
                .toLowerCase(Locale.ROOT);
    }

    /**
     * 读取记录中指定下标的单元格并去空格，空串转为 null。
     *
     * @param record 记录
     * @param index  下标
     * @return 去空格后的值或 null
     */
    private static String cell(List<String> record, int index) {
        if (index < 0 || index >= record.size()) {
            return null;
        }
        String value = record.get(index).trim();
        return value.isEmpty() ? null : value;
    }

    /**
     * 判断记录是否整行为空。
     *
     * @param record 记录
     * @return 所有单元格都为空白时为 true
     */
    private static boolean isBlankRecord(List<String> record) {
        for (String cell : record) {
            if (cell != null && !cell.trim().isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /**
     * 把 CSV 文本切分为记录。
     *
     * <p>手写状态机而不是按逗号 {@code split}：用户名或备注里可能包含逗号与引号，
     * 直接切分会把一行拆成错位的多列。支持 {@code ""} 转义，引号外的换行结束记录。</p>
     *
     * @param text 去掉 BOM 后的 CSV 文本
     * @return 记录列表，每条记录是单元格列表
     */
    private static List<List<String>> splitRecords(String text) {
        List<List<String>> records = new ArrayList<>();
        List<String> record = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        boolean cellStarted = false;

        for (int index = 0; index < text.length(); index += 1) {
            char current = text.charAt(index);
            if (quoted) {
                if (current == '"') {
                    // 连续两个引号表示一个字面引号；否则结束引用段。
                    if (index + 1 < text.length() && text.charAt(index + 1) == '"') {
                        cell.append('"');
                        index += 1;
                    } else {
                        quoted = false;
                    }
                } else {
                    cell.append(current);
                }
                continue;
            }
            if (current == '"' && !cellStarted) {
                quoted = true;
                cellStarted = true;
                continue;
            }
            if (current == ',') {
                record.add(cell.toString());
                cell.setLength(0);
                cellStarted = false;
                continue;
            }
            if (current == '\r' || current == '\n') {
                // \r\n 只算一次换行。
                if (current == '\r'
                        && index + 1 < text.length()
                        && text.charAt(index + 1) == '\n') {
                    index += 1;
                }
                record.add(cell.toString());
                cell.setLength(0);
                cellStarted = false;
                records.add(record);
                record = new ArrayList<>();
                continue;
            }
            cell.append(current);
            cellStarted = true;
        }
        // 文件末尾没有换行时补上最后一条记录；仅有末尾换行则不产生空记录。
        if (cellStarted || !record.isEmpty()) {
            record.add(cell.toString());
            records.add(record);
        }
        return records;
    }

    /**
     * 一条已解析的导入行。
     *
     * @param line        CSV 行号，表头为第 1 行
     * @param identifier  用户号（或用户名、完整邮箱）
     * @param roleCode    目标角色编码；null 表示不改角色
     * @param status      目标状态：1 启用、0 封禁；null 表示不改状态
     * @param bannedUntil 封禁截止时间；仅 status=0 时可能非空
     * @param errors      字段级错误；非空时该行不得执行
     */
    public record Row(
            int line,
            String identifier,
            String roleCode,
            Integer status,
            LocalDateTime bannedUntil,
            List<String> errors
    ) {
    }
}
