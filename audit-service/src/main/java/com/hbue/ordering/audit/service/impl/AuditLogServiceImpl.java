package com.hbue.ordering.audit.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hbue.ordering.audit.mapper.ManagementAuditLogMapper;
import com.hbue.ordering.audit.model.AuditLogQuery;
import com.hbue.ordering.audit.model.ManagementAuditLogDO;
import com.hbue.ordering.audit.service.AuditLogService;
import com.hbue.ordering.audit.vo.AuditLogPageVO;
import com.hbue.ordering.audit.vo.AuditLogVO;
import com.hbue.ordering.common.web.audit.AuditEvent;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

/**
 * 审计流水服务实现。
 *
 * <p>写库走 MyBatis-Plus 的 {@link ManagementAuditLogMapper}，账号 {@code audit_writer}
 * 只有 {@code INSERT} / {@code SELECT}；重复投递靠 {@code event_id} 唯一索引配合
 * {@code ON DUPLICATE KEY UPDATE audit_id = audit_id} 静默跳过，既不报错也不改动历史行。</p>
 *
 * <p>查询用条件构造器而不再手拼 SQL：字段名由 Lambda 引用保证，条件为空时不进入
 * {@code WHERE}，参数一律绑定。唯一保留手写片段的是关键词模糊匹配，因为需要
 * 对 {@code %} {@code _} 做转义，而 MP 的 {@code like()} 不转义。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@Service
public class AuditLogServiceImpl implements AuditLogService {

    /**
     * 落库时统一按 UTC+8 解释事件时间，不随容器默认时区漂移。
     */
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    /**
     * 单页最大条数。上限写死在服务端，避免调用方用 {@code size=100000} 把库拖垮。
     */
    private static final int MAX_PAGE_SIZE = 200;

    /**
     * 审计流水数据访问。
     */
    private final ManagementAuditLogMapper auditLogMapper;

    /**
     * JSON 序列化器，用于把 before/after 快照写进 JSON 列。
     */
    private final ObjectMapper objectMapper;

    /**
     * 创建审计服务实现。
     *
     * @param auditLogMapper 审计流水数据访问
     * @param objectMapper   JSON 序列化器
     */
    public AuditLogServiceImpl(ManagementAuditLogMapper auditLogMapper, ObjectMapper objectMapper) {
        this.auditLogMapper = auditLogMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 写入一条审计事件，重复投递幂等跳过。
     *
     * <p>写入前逐列按列宽截断：数据库列宽是硬约束，一个超长的 {@code userAgent}
     * 会让整条审计都写不进去，而审计宁可少一个字符也不该整条丢失。</p>
     *
     * @param event 审计事件
     */
    @Override
    public void record(AuditEvent event) {
        ManagementAuditLogDO row = new ManagementAuditLogDO();
        row.setEventId(cut(event.eventId(), 64));
        row.setRequestId(cut(event.requestId(), 64));
        row.setOccurredAt(LocalDateTime.ofInstant(event.occurredAt(), ZONE));
        row.setServiceName(cut(event.serviceName(), 32));
        row.setActorUserId(event.actorUserId());
        // 角色列非空：无法解析时上游已填 ANONYMOUS，这里再兜一层，避免整行因空值被拒。
        row.setActorRole(event.actorRole() == null || event.actorRole().isBlank()
                ? AuditEvent.ANONYMOUS : cut(event.actorRole(), 32));
        row.setAction(cut(event.action(), 48));
        row.setTargetType(cut(event.targetType(), 32));
        row.setTargetId(cut(event.targetId(), 64));
        row.setOutcome(cut(event.outcome(), 16));
        row.setErrorCode(cut(event.errorCode(), 64));
        row.setBeforeState(toJson(event.before()));
        row.setAfterState(toJson(event.after()));
        row.setClientIp(cut(event.clientIp(), 45));
        row.setUserAgent(cut(event.userAgent(), AuditEvent.USER_AGENT_MAX_LENGTH));

        // 返回 0 表示命中唯一索引已存在，属于正常的重投，不视为失败。
        auditLogMapper.insertIgnoreDuplicate(row);
    }

    /**
     * 分页查询审计流水。
     *
     * <p>时间区间取左闭右开（{@code >= from} 且 {@code < to}），前端按「天」筛选时
     * 不会因为 23:59:59.999 的毫秒误差漏掉最后一条。</p>
     *
     * <p>排序按发生时间倒序，再按自增主键倒序兜底：同一秒内多条记录的顺序因此稳定，
     * 翻页时不会出现重复或遗漏。</p>
     *
     * @param query 查询条件
     * @return 分页结果
     */
    @Override
    public AuditLogPageVO query(AuditLogQuery query) {
        // 页码与条数在这里收敛，控制器不重复校验；size 上限防全表扫描。
        int pageNo = Math.max(1, query.page());
        int size = Math.min(MAX_PAGE_SIZE, Math.max(1, query.size()));

        LambdaQueryWrapper<ManagementAuditLogDO> wrapper = Wrappers.lambdaQuery();
        wrapper.ge(query.from() != null, ManagementAuditLogDO::getOccurredAt, query.from())
                .lt(query.to() != null, ManagementAuditLogDO::getOccurredAt, query.to())
                .eq(query.actorUserId() != null, ManagementAuditLogDO::getActorUserId, query.actorUserId())
                .eq(hasText(query.action()), ManagementAuditLogDO::getAction, trim(query.action()))
                .eq(hasText(query.targetType()), ManagementAuditLogDO::getTargetType, trim(query.targetType()))
                .eq(hasText(query.targetId()), ManagementAuditLogDO::getTargetId, trim(query.targetId()))
                // 结果列统一大写存储，这里把用户输入也抬上去，避免大小写导致查不到。
                .eq(hasText(query.outcome()), ManagementAuditLogDO::getOutcome, upper(trim(query.outcome())));

        if (hasText(query.keyword())) {
            // 五个字段 OR 模糊。用 apply 的 {0} 占位符绑定参数，不拼字符串；
            // 不用 like()，因为它不会转义输入里的 % 与 _。
            String pattern = likePattern(query.keyword().trim());
            wrapper.and(w -> w.apply("action LIKE {0}", pattern)
                    .or().apply("service_name LIKE {0}", pattern)
                    .or().apply("target_type LIKE {0}", pattern)
                    .or().apply("target_id LIKE {0}", pattern)
                    .or().apply("actor_role LIKE {0}", pattern));
        }

        wrapper.orderByDesc(ManagementAuditLogDO::getOccurredAt)
                .orderByDesc(ManagementAuditLogDO::getAuditId);

        // total 由分页插件生成 COUNT 语句得出，不额外查一次。
        Page<ManagementAuditLogDO> result = auditLogMapper.selectPage(new Page<>(pageNo, size), wrapper);
        List<AuditLogVO> records = result.getRecords().stream().map(this::toVO).toList();
        return new AuditLogPageVO(records, result.getTotal(), pageNo, size);
    }

    /**
     * 把审计行转换为展示对象。
     *
     * @param row 审计行
     * @return 展示对象
     */
    private AuditLogVO toVO(ManagementAuditLogDO row) {
        return new AuditLogVO(
                row.getAuditId(),
                row.getEventId(),
                row.getRequestId(),
                row.getOccurredAt(),
                row.getServiceName(),
                row.getActorUserId(),
                row.getActorRole(),
                row.getAction(),
                row.getTargetType(),
                row.getTargetId(),
                row.getOutcome(),
                row.getErrorCode(),
                row.getBeforeState(),
                row.getAfterState(),
                row.getClientIp(),
                row.getUserAgent()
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
     * 构造 LIKE 模式串，转义用户输入里的通配符，避免一个 {@code %} 就全表匹配。
     *
     * <p>反斜杠必须最先替换，否则后续插入的转义反斜杠会被再次转义。</p>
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
     * @return 截断后的值；入参为空时返回 null
     */
    private static String cut(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    /**
     * 去掉首尾空白；入参为空时返回 null，避免把 {@code " "} 当成有意义的过滤值。
     *
     * @param value 原值
     * @return 去空白后的值
     */
    private static String trim(String value) {
        return value == null ? null : value.trim();
    }

    /**
     * 转大写，与库里统一的取值对齐。
     *
     * @param value 原值
     * @return 大写值
     */
    private static String upper(String value) {
        return value == null ? null : value.toUpperCase();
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
