package com.hbue.ordering.statistics.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.AuditEvent;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import com.hbue.ordering.statistics.service.AuditLogService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 审计事件接收接口。
 *
 * <p>仅供内网各业务服务的 {@code AuditPublisher} 调用，没有网关映射，每次请求都校验
 * {@code X-Internal-Token}。外部无法直接写入审计表。</p>
 *
 * <p>写入失败时不吞异常：调用方据此重试并最终落兜底文件，比「接收端假装成功、
 * 审计静默丢失」安全得多。幂等由 {@code event_id} 唯一索引保证，
 * 重复投递不会被记成两条。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@RestController
@RequestMapping("/internal/audit")
public class AuditIngestController {

    /**
     * 接收侧日志，仅用于记录被拒的畸形事件。
     */
    private static final Logger LOG = LoggerFactory.getLogger(AuditIngestController.class);

    /**
     * 审计流水服务。
     */
    private final AuditLogService auditLogService;

    /**
     * 服务间共享密钥校验器。
     */
    private final InternalScopeTokenVerifier verifier;

    /**
     * 创建接收接口。
     *
     * @param auditLogService 审计流水服务
     * @param verifier        内部调用凭据校验器
     */
    public AuditIngestController(AuditLogService auditLogService,
                                 InternalScopeTokenVerifier verifier) {
        this.auditLogService = auditLogService;
        this.verifier = verifier;
    }

    /**
     * 接收一条审计事件。
     *
     * @param token 内部调用共享密钥
     * @param event 审计事件
     * @return 空响应
     */
    @PostMapping("/events")
    public ApiResponse<Void> ingest(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestBody AuditEvent event
    ) {
        verifier.verify(token);

        // 缺事件标识就无法幂等，也无法回溯。这类载荷属于生产者缺陷，直接丢弃并告警：
        // 若返回 4xx，发送方会把它写进兜底文件，而回放时同样会被拒，那条脏数据就永远卡在文件里。
        if (event == null || event.eventId() == null || event.eventId().isBlank()
                || event.action() == null || event.action().isBlank()) {
            LOG.warn("丢弃缺少必要字段的审计事件 service={} action={}",
                    event == null ? null : event.serviceName(),
                    event == null ? null : event.action());
            return ApiResponse.<Void>success(null);
        }
        auditLogService.record(event);
        return ApiResponse.<Void>success(null);
    }
}
