package com.hbue.ordering.statistics.service;

import com.hbue.ordering.common.web.audit.AuditEvent;
import com.hbue.ordering.statistics.model.AuditLogQuery;
import com.hbue.ordering.statistics.vo.AuditLogPageVO;

/**
 * 审计流水服务。
 *
 * <p>写入只做追加：不提供有任何修改或删除语义的方法，数据库账号也没有
 * {@code UPDATE} / {@code DELETE} 权限，两层都堵住。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
public interface AuditLogService {

    /**
     * 写入一条审计事件。同一 {@code eventId} 重复投递时幂等跳过。
     *
     * @param event 审计事件
     */
    void record(AuditEvent event);

    /**
     * 分页查询审计流水。
     *
     * @param query 查询条件
     * @return 分页结果，按发生时间倒序
     */
    AuditLogPageVO query(AuditLogQuery query);
}
