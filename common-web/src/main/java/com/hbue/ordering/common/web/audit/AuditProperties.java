package com.hbue.ordering.common.web.audit;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 审计上报配置。
 *
 * <p>采集地址默认指向统计服务的内部接收接口。内部接口用 {@code internal.scope.token}
 * 保护，与各服务已有的服务间凭据同一把密钥，不额外引入新配置项。</p>
 *
 * <p>本地开发可直接用默认值；容器部署时通过环境变量
 * {@code AUDIT_COLLECTOR_URL} 覆盖为服务名地址或内网域名。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@Component
@ConfigurationProperties(prefix = "audit")
public class AuditProperties {

    /**
     * 是否开启上报。关闭后仅保留本地 AUDIT 日志通道，不产生网络调用。
     */
    private boolean enabled = true;

    /**
     * 审计事件接收地址。
     */
    private String collectorUrl = "http://127.0.0.1:9111/internal/audit/events";

    /**
     * 本地待发队列容量。队列满时直接落兜底文件，不阻塞业务线程。
     */
    private int queueCapacity = 1024;

    /**
     * 上报失败时的兜底文件。启动后按分钟回放，成功即移除。
     */
    private String fallbackFile = "logs/audit/pending.log";

    /**
     * 单次上报的 HTTP 超时秒数。
     */
    private int timeoutSeconds = 2;

    /**
     * 兜底文件的单行最大保留条数，超出后丢弃最旧行，避免磁盘被无限占用。
     */
    private int fallbackMaxLines = 5000;

    /**
     * 兜底文件回放间隔毫秒数。
     */
    private long replayDelayMs = 60_000L;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getCollectorUrl() {
        return collectorUrl;
    }

    public void setCollectorUrl(String collectorUrl) {
        this.collectorUrl = collectorUrl;
    }

    public int getQueueCapacity() {
        return queueCapacity;
    }

    public void setQueueCapacity(int queueCapacity) {
        this.queueCapacity = queueCapacity;
    }

    public String getFallbackFile() {
        return fallbackFile;
    }

    public void setFallbackFile(String fallbackFile) {
        this.fallbackFile = fallbackFile;
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(int timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    public int getFallbackMaxLines() {
        return fallbackMaxLines;
    }

    public void setFallbackMaxLines(int fallbackMaxLines) {
        this.fallbackMaxLines = fallbackMaxLines;
    }

    public long getReplayDelayMs() {
        return replayDelayMs;
    }

    public void setReplayDelayMs(long replayDelayMs) {
        this.replayDelayMs = replayDelayMs;
    }
}
