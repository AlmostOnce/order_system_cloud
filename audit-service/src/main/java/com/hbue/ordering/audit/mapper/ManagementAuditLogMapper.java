package com.hbue.ordering.audit.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.audit.model.ManagementAuditLogDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

/**
 * 审计流水的数据访问。
 *
 * <p>查询走 {@link BaseMapper} 的条件构造器；只有插入是自定义注解 SQL，原因是幂等：
 * 消息至少投递一次，重复行必须被唯一索引挡住，而 {@code BaseMapper.insert} 无法把
 * 「唯一键冲突」与其它写库错误区分开。</p>
 *
 * <p><b>关于继承来的 update / delete 方法</b>：本接口确实能调到它们，但数据库账号
 * {@code audit_writer} 没有 {@code UPDATE} / {@code DELETE} 权限，误调用会抛
 * {@code command denied}。这是有意保留的纵深防御——代码层留口，数据层封死，
 * 错误立刻暴露而不是悄悄改掉历史审计。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@Mapper
public interface ManagementAuditLogMapper extends BaseMapper<ManagementAuditLogDO> {

    /**
     * 插入一条审计流水；{@code event_id} 冲突时由调用方按幂等跳过处理。
     *
     * <p>刻意使用纯 {@code INSERT} 而不是 {@code ON DUPLICATE KEY UPDATE}：后者即使
     * 只写 {@code audit_id = audit_id}，MySQL 也要求账号具备该表的 {@code UPDATE} 权限，
     * 而 {@code audit_writer} 只有 {@code INSERT} / {@code SELECT}。一旦依赖它，所有写入
     * 都会以 {@code UPDATE command denied} 失败——审计服务启动正常、消费也正常，却一条都
     * 入不了库，故障还只出现在消费重试里。</p>
     *
     * <p>幂等由服务层捕获 {@code DuplicateKeyException} 完成：冲突说明同一条事件被重投，
     * 属于至少一次投递的正常现象。这样既保住「写审计的账号改不了审计」的数据层边界，
     * 又不会把重复投递当成失败触发无谓重试。</p>
     *
     * @param row 审计行
     * @return 影响行数，正常插入为 1
     */
    @Insert("""
            INSERT INTO management_audit_log
                (event_id, request_id, occurred_at, service_name, actor_user_id, actor_role,
                 action, target_type, target_id, outcome, error_code,
                 before_state, after_state, client_ip, user_agent)
            VALUES (#{eventId}, #{requestId}, #{occurredAt}, #{serviceName}, #{actorUserId}, #{actorRole},
                    #{action}, #{targetType}, #{targetId}, #{outcome}, #{errorCode},
                    #{beforeState}, #{afterState}, #{clientIp}, #{userAgent})
            """)
    int insertRow(ManagementAuditLogDO row);
}
