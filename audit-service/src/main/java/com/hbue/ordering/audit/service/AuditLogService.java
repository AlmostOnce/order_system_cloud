package com.hbue.ordering.audit.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.audit.model.ManagementAuditLogDO;
import com.hbue.ordering.audit.model.AuditLogQuery;
import com.hbue.ordering.audit.vo.AuditLogPageVO;
import com.hbue.ordering.audit.vo.AuditLogVO;
import com.hbue.ordering.common.web.audit.AuditEvent;

import java.util.List;

/**
 * 审计流水服务。
 *
 * <p>写入只做追加：不提供任何带修改或删除语义的方法，数据库账号也没有
 * {@code UPDATE} / {@code DELETE} 权限，代码与数据两层都堵住。</p>
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
public interface AuditLogService extends IService<ManagementAuditLogDO> {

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

    /**
     * 按查询条件导出审计流水。
     *
     * <p>导出是审计数据的批量外带通道，必须与页面共用同一套条件与脱敏规则，
     * 否则它就成了绕过页面的手段。条数上限由实现方收敛，超出时直接拒绝，
     * 不做「静默截断」——少导出的行没人会发现，比报错更危险。</p>
     *
     * @param query 查询条件，分页参数忽略
     * @return 审计流水，按发生时间倒序
     */
    List<AuditLogVO> export(AuditLogQuery query);

    /**
     * 返回审计流水的可查询保留天数。
     *
     * <p>页面用它展示口径，不自行硬编码；超期记录仍在库中，但不参与查询与导出。</p>
     *
     * @return 保留天数
     */
    int retentionDays();
}
