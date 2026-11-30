package com.hbue.ordering.statistics.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hbue.ordering.common.web.audit.AuditEvent;
import com.hbue.ordering.statistics.model.AuditLogQuery;
import com.hbue.ordering.statistics.service.AuditLogService;
import com.hbue.ordering.statistics.vo.AuditLogPageVO;
import com.hbue.ordering.statistics.vo.AuditLogVO;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * 审计流水服务实现。
 *
 * <p>写入走独立数据源 {@code auditDataSource}，账号 {@code audit_writer} 只有
 * {@code INSERT} 与 {@code SELECT}；重复投递靠 {@code uk_audit_event} 唯一索引
 * 配合 {@code ON DUPLICATE KEY UPDATE audit_id = audit_id} 静默跳过，
 * 既不报错也不改动已有的历史行。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@Service
public class AuditLogServiceImpl implements AuditLogService {

    /**
     * 入库语句。
     *
     * <p>冲突时把主键赋给它自己，等于「什么都不做」。不能写 {@code UPDATE 某业务字段 = VALUES(...)}，
     * 那会让审计行变成可被覆盖的，失去只追加语义。</p>
     */
    private static final String INSERT_SQL = """
            INSERT INTO management_audit_log
                (event_id, request_id, occurred_at, service_name, actor_user_id, actor_role,
                 action, target_type, target_id, outcome, error_code,
                 before_state, after_state, client_ip, user_agent)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE audit_id = audit_id
            """;

    /**
     * 查询字段清单，顺序与 {@link #ROW_MAPPER} 一致。
     */
    private static final String SELECT_COLUMNS = """
            SELECT audit_id, event_id, request_id, occurred_at, service_name, actor_user_id,
                   actor_role, action, target_type, target_id, outcome, error_code,
                   before_state, after_state, client_ip, user_agent
            FROM management_audit_log
            """;

    /**
     * 默认时区。审计时间统一按开发与生产约定的 UTC+8 落库，不随容器默认时区漂移。
     */
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    /**
     * 单页最大条数，防止一次拉全表。
     */
    private static final int MAX_PAGE_SIZE = 200;

    /**
     * 审计库模板。
     */
    private final JdbcTemplate auditJdbcTemplate;

    /**
     * JSON 序列化器，用于把 before/after 快照写进 JSON 列。
     */
    private final ObjectMapper objectMapper;

    /**
     * 行映射器。
     */
    private static final RowMapper<AuditLogVO> ROW_MAPPER =
            AuditLogServiceImpl::mapRow;

    /**
     * 创建审计服务。
     *
     * @param auditJdbcTemplate 审计库专用模板
     * @param objectMapper      JSON 序列化器
     */
    public AuditLogServiceImpl(
            @Qualifier("auditJdbcTemplate") JdbcTemplate auditJdbcTemplate,
            ObjectMapper objectMapper
    ) {
        this.auditJdbcTemplate = auditJdbcTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * 写入一条审计事件，重复投递幂等跳过。
     *
     * @param event 审计事件
     */
    @Override
    public void record(AuditEvent event) {
        auditJdbcTemplate.update(INSERT_SQL,
                cut(event.eventId(), 64),
                cut(event.requestId(), 64),
                LocalDateTime.ofInstant(event.occurredAt(), ZONE),
                cut(event.serviceName(), 32),
                event.actorUserId(),
                // 角色列非空：无法解析时上游已填 ANONYMOUS，这里再兜一层，避免整行因空值被拒。
                event.actorRole() == null || event.actorRole().isBlank()
                        ? AuditEvent.ANONYMOUS : cut(event.actorRole(), 32),
                cut(event.action(), 48),
                cut(event.targetType(), 32),
                cut(event.targetId(), 64),
                cut(event.outcome(), 16),
                cut(event.errorCode(), 64),
                toJson(event.before()),
                toJson(event.after()),
                cut(event.clientIp(), 45),
                cut(event.userAgent(), AuditEvent.USER_AGENT_MAX_LENGTH)
        );
    }

    /**
     * 分页查询审计流水。
     *
     * @param query 查询条件
     * @return 分页结果
     */
    @Override
    public AuditLogPageVO query(AuditLogQuery query) {
        int page = Math.max(1, query.page());
        int size = Math.min(MAX_PAGE_SIZE, Math.max(1, query.size()));

        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (query.from() != null) {
            where.append(" AND occurred_at >= ?");
            args.add(query.from());
        }
        if (query.to() != null) {
            where.append(" AND occurred_at < ?");
            args.add(query.to());
        }
        if (query.actorUserId() != null) {
            where.append(" AND actor_user_id = ?");
            args.add(query.actorUserId());
        }
        if (hasText(query.action())) {
            where.append(" AND action = ?");
            args.add(query.action().trim());
        }
        if (hasText(query.targetType())) {
            where.append(" AND target_type = ?");
            args.add(query.targetType().trim());
        }
        if (hasText(query.targetId())) {
            where.append(" AND target_id = ?");
            args.add(query.targetId().trim());
        }
        if (hasText(query.outcome())) {
            where.append(" AND outcome = ?");
            args.add(query.outcome().trim().toUpperCase());
        }
        if (hasText(query.keyword())) {
            where.append(" AND (action LIKE ? OR service_name LIKE ? OR target_type LIKE ?"
                    + " OR target_id LIKE ? OR actor_role LIKE ?)");
            String like = likePattern(query.keyword().trim());
            for (int i = 0; i < 5; i++) {
                args.add(like);
            }
        }

        Long total = auditJdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM management_audit_log" + where,
                Long.class,
                args.toArray()
        );

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) (page - 1) * size);
        List<AuditLogVO> records = auditJdbcTemplate.query(
                SELECT_COLUMNS + where + " ORDER BY occurred_at DESC, audit_id DESC LIMIT ? OFFSET ?",
                ROW_MAPPER,
                pageArgs.toArray()
        );

        return new AuditLogPageVO(records, total == null ? 0L : total, page, size);
    }

    /**
     * 把一行结果集映射为展示对象。
     *
     * @param rs     结果集
     * @param rowNum 行号
     * @return 审计流水
     * @throws SQLException 读取失败
     */
    private static AuditLogVO mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new AuditLogVO(
                rs.getLong("audit_id"),
                rs.getString("event_id"),
                rs.getString("request_id"),
                rs.getObject("occurred_at", LocalDateTime.class),
                rs.getString("service_name"),
                rs.getObject("actor_user_id", Long.class),
                rs.getString("actor_role"),
                rs.getString("action"),
                rs.getString("target_type"),
                rs.getString("target_id"),
                rs.getString("outcome"),
                rs.getString("error_code"),
                rs.getString("before_state"),
                rs.getString("after_state"),
                rs.getString("client_ip"),
                rs.getString("user_agent")
        );
    }

    /**
     * 序列化快照。序列化失败时写空，不让一条脏数据挡住整条审计。
     *
     * @param value 快照对象
     * @return JSON 字符串；失败或为空时返回 null
     */
    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 构造 LIKE 模式串，转义用户输入里的通配符，避免 {@code %} 被当成全表匹配。
     *
     * @param keyword 原样关键词
     * @return 含首尾通配符的模式串
     */
    private static String likePattern(String keyword) {
        String escaped = keyword
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }

    /**
     * 按列宽截断，避免超长字段让整条审计写入失败。
     *
     * @param value 原值
     * @param max   最大长度
     * @return 截断后的值
     */
    private static String cut(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    /**
     * 判断字符串是否有内容。
     *
     * @param value 待判断值
     * @return 非 null 且含非空白字符时为 true
     */
    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
