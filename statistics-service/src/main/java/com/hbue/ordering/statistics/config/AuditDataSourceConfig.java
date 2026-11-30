package com.hbue.ordering.statistics.config;

import com.alibaba.druid.pool.DruidDataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 审计库的独立 JdbcTemplate。
 *
 * <p>审计表放在独立的 {@code audit_db}，用只授 {@code INSERT} / {@code SELECT} 的
 * {@code audit_writer} 账号连接。它与主数据源 {@code statistics_db} 的授权互不相交，
 * 因此即便统计服务自身的代码被改坏，也删不掉审计流水。</p>
 *
 * <p>关键取舍：连接池只在方法内部创建并直接交给 {@link JdbcTemplate}，
 * <b>不注册成 {@code DataSource} bean</b>。容器里出现第二个 {@code DataSource} 会让
 * MyBatis-Plus 的 {@code @ConditionalOnSingleCandidate} 不成立，主数据源的
 * {@code SqlSessionFactory} 随之不创建，报表与投影的 Mapper 会全部失效。
 * 审计只有一张表、没有关联查询和动态 SQL 收益，用 {@code JdbcTemplate} 单独持有一个
 * 小连接池，比再配一套 {@code SqlSessionFactory} 加独立 {@code @MapperScan} 包简单得多。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@Configuration(proxyBeanMethods = false)
public class AuditDataSourceConfig {

    /**
     * 审计库专用模板。
     *
     * @param properties 审计库连接参数
     * @return 绑定审计库的 JdbcTemplate
     */
    @Bean(name = "auditJdbcTemplate")
    public JdbcTemplate auditJdbcTemplate(AuditDatabaseProperties properties) {
        DruidDataSource dataSource = new DruidDataSource();
        dataSource.setUrl(properties.getUrl());
        dataSource.setUsername(properties.getUsername());
        dataSource.setPassword(properties.getPassword());
        dataSource.setDriverClassName(properties.getDriverClassName());
        dataSource.setMaxActive(properties.getMaxActive());
        // 审计写入不能拖慢业务：拿不到连接就快速失败，由上报方落兜底文件重试。
        dataSource.setMaxWait(properties.getMaxWaitSeconds() * 1000L);
        dataSource.setTestOnBorrow(false);
        dataSource.setTestWhileIdle(true);
        dataSource.setValidationQuery("SELECT 1");
        // 与主数据源一致：审计时间按 UTC+8 会话解释，不随容器默认时区漂移。
        dataSource.setConnectionInitSqls(java.util.List.of("SET SESSION time_zone = '+08:00'"));
        return new JdbcTemplate(dataSource);
    }
}
