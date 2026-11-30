package com.hbue.ordering.common.web.audit;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 审计上报配置。
 *
 * <p>只剩两项：是否开启、投到哪个绑定。接收地址、队列容量、重试次数、兜底文件路径
 * 这些都已交给消息中间件，不再由业务代码配置。</p>
 *
 * <p>输出绑定本身（主题、binder、发送超时）定义在 common-web 的 {@code audit-mq.yml}，
 * 各服务通过 {@code spring.config.import} 引入即可，不需要逐服务抄一份。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@Component
@ConfigurationProperties(prefix = "audit")
public class AuditProperties {

    /**
     * 是否开启上报。关闭后仅保留本地 AUDIT 日志通道，不产生任何网络调用。
     */
    private boolean enabled = true;

    /**
     * 输出绑定名，需与 {@code audit-mq.yml} 中的 binding 名一致。
     */
    private String bindingName = "auditEvents-out-0";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getBindingName() {
        return bindingName;
    }

    public void setBindingName(String bindingName) {
        this.bindingName = bindingName;
    }
}
