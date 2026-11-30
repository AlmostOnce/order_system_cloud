package com.hbue.ordering.statistics.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 审计库连接参数。
 *
 * <p>刻意做成普通配置对象而不是 {@code DataSource} bean：容器里一旦出现第二个
 * {@code DataSource}，MyBatis-Plus 的 {@code @ConditionalOnSingleCandidate} 条件不再成立，
 * 主数据源的 {@code SqlSessionFactory} 会整个不创建，业务 Mapper 全部失效。
 * 审计表只有一张、只用 {@code JdbcTemplate}，没必要为此动摇主数据源的自动装配。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@Component
@ConfigurationProperties(prefix = "audit.datasource")
public class AuditDatabaseProperties {

    /**
     * JDBC 连接串。
     */
    private String url;

    /**
     * 账号，生产中应为只授 INSERT / SELECT 的 audit_writer。
     */
    private String username;

    /**
     * 密码。
     */
    private String password;

    /**
     * 驱动类名。
     */
    private String driverClassName = "com.mysql.cj.jdbc.Driver";

    /**
     * 连接池最大连接数。审计写入是低频操作，不需要大池子。
     */
    private int maxActive = 4;

    /**
     * 获取连接的超时秒数。
     */
    private int maxWaitSeconds = 3;

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public String getDriverClassName() {
        return driverClassName;
    }

    public void setDriverClassName(String driverClassName) {
        this.driverClassName = driverClassName;
    }

    public int getMaxActive() {
        return maxActive;
    }

    public void setMaxActive(int maxActive) {
        this.maxActive = maxActive;
    }

    public int getMaxWaitSeconds() {
        return maxWaitSeconds;
    }

    public void setMaxWaitSeconds(int maxWaitSeconds) {
        this.maxWaitSeconds = maxWaitSeconds;
    }
}
