package com.hbue.ordering.audit.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.audit.model.ManagementAuditLogDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

/**
 * 审计流水的数据访问。
 *
 * <p>查询走 {@link BaseMapper} 的条件构造器；只有插入是自定义注解 SQL，原因是幂等：
 * 消息至少投递一次，重复行必须被唯一索引静默跳过，而 {@code BaseMapper.insert}
 * 无法表达 {@code ON DUPLICATE KEY}。</p>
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
     * 插入一条审计流水；{@code event_id} 冲突时不做任何改动。
     *
     * <p>冲突分支写 {@code audit_id = audit_id} 而不是更新业务字段：一旦允许覆盖，
     * 审计行就失去「只追加」语义，事后无法自证未被篡改。</p>
     *
     * <p>冲突不计入错误：MySQL 对「无实际更新的重复键」返回影响行数 0，与成功插入
     * 一样正常返回，因此消费端不需要区分首次投递与重投。</p>
     *
     * @param row 审计行
     * @return 影响行数，重复时为 0
     */
    @Insert("""
            INSERT INTO management_audit_log
                (event_id, request_id, occurred_at, service_name, actor_user_id, actor_role,
                 action, target_type, target_id, outcome, error_code,
                 before_state, after_state, client_ip, user_agent)
            VALUES (#{eventId}, #{requestId}, #{occurredAt}, #{serviceName}, #{actorUserId}, #{actorRole},
                    #{action}, #{targetType}, #{targetId}, #{outcome}, #{errorCode},
                    #{beforeState}, #{afterState}, #{clientIp}, #{userAgent})
            ON DUPLICATE KEY UPDATE audit_id = audit_id
            """)
    int insertIgnoreDuplicate(ManagementAuditLogDO row);
}
