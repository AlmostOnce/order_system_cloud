# audit-service 拆分实施文档

| 项 | 内容 |
|---|---|
| 文档状态 | 已实施（2026-12-01；运行期联调见 §16） |
| 编写日期 | 2026-11-30 |
| 涉及仓库 | `order_system_cloud`（后端）、`oreder_sys_cloud_admin`（管理端） |
| 前置文档 | `oreder_sys_cloud_admin/docs/ADMIN_AUDIT_PLAN.md` |
| 目标 | 把审计的「消费 + 落库 + 查询」从 `statistics-service` 拆成独立服务 `audit-service` |

---

## 0. 一页纸结论

拆。拆完 `audit-service` 单库单数据源，MyBatis-Plus 回到最普通的用法，`statistics-service` 只剩 `statistics_db` 一个数据源，之前那个「连接池不注册成 bean」的技巧可以整个删掉。

拆分成立的理由是三条判据，不是「因为这张表在另一个库」：

1. **数据生命周期不同**：审计只追加、保留 6 个月到 3 年；统计明细是短期可重建的投影。备份、归档、清理策略无法共用。
2. **访问主体不同**：审计只给 `SYSTEM_ADMIN`；统计给总经理和各级管理者。两个安全域。
3. **演进节奏不同**：审计后续要接导出、留存清理、哈希链防篡改；统计跟着业务报表走。

代价必须写明：拆完它是一个只有「一个消费者 + 两个接口」的服务。它要靠第 15 节的演进事项才能撑起一个进程，否则只是换了个地方放代码。

---

## 1. 决策记录

### 1.1 已否决的方案

| 方案 | 否决理由 |
|---|---|
| 留在 `statistics-service` 用 `JdbcTemplate` | 手拼 WHERE、位置参数、手写 `RowMapper`，与项目其余持久层风格不一致 |
| 留在 `statistics-service` 手动装配第二套 `SqlSessionFactory` | 主库的分页插件、驼峰、逻辑删除要逐项复刻，漏一项静默出错（分页插件没搬 → `selectPage` 返回全量） |
| 引入 `dynamic-datasource` 路由 | 需要把 `spring.datasource.druid.*` 迁到 `spring.datasource.dynamic.datasource.master.druid.*` 并排除 `DruidDataSourceAutoConfigure`，为一个低频写库引入路由框架不划算 |
| Spring Data JDBC | 需新增依赖与 JSON 列 `Converter`，自动配置同样卡单数据源条件，绕一圈回到手动装配 |
| 审计表并入 `statistics_db` | 违反「写审计的账号不能删审计」：`statistics_service` 对 `statistics_db` 有全权 |

### 1.2 拆分的边界声明

`audit-service` **不是**「为一张表起的服务」。它能站住的唯一前提是承接完整审计域：接收、存储、查询、导出、留存、防篡改。如果只做前两项，应当回退到「留在统计服务 + 注解 Mapper」。

---

## 2. 目标架构

```
16 个业务服务（@Audited / ManagementAuditLogger）
        │  StreamBridge
        ▼
  RocketMQ  audit-events-v1
        │  消费组 audit-v1
        ▼
  audit-service ──► audit_db.management_audit_log
        ▲                 （账号 audit_writer：仅 INSERT / SELECT）
        │  /api/audit/**
  API 网关（9090）
        ▲
  管理端 /audit 页面（SYSTEM_ADMIN）
```

关键约束：

- `audit-service` 是**唯一**持有 `audit_db` 连接的服务。
- 业务服务不直连该库，只投消息。
- `statistics-service` 拆分后不再有任何审计表、审计数据源、审计消费。

---

## 3. 模块骨架

### 3.1 父 pom

`pom.xml` 的 `<modules>` 增加一行：

```xml
<module>audit-service</module>
```

放在 `statistics-service` 之后即可，Maven reactor 会自行排序。

### 3.2 `audit-service/pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.hbue.ordering</groupId>
        <artifactId>order-system-cloud</artifactId>
        <version>1.0.0-SNAPSHOT</version>
        <relativePath>../pom.xml</relativePath>
    </parent>

    <artifactId>audit-service</artifactId>
    <name>audit-service</name>

    <dependencies>
        <!-- 统一响应、全局异常、JWT 身份转换；审计查询只按角色鉴权，不需要用户服务回查。 -->
        <dependency>
            <groupId>com.hbue.ordering</groupId>
            <artifactId>common-web</artifactId>
            <version>1.0.0-SNAPSHOT</version>
        </dependency>
        <!-- JwtDecoder 校验访问令牌黑名单时使用。 -->
        <dependency>
            <groupId>com.hbue.ordering</groupId>
            <artifactId>common-redis</artifactId>
            <version>1.0.0-SNAPSHOT</version>
        </dependency>

        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-jdbc</artifactId>
            <exclusions>
                <exclusion>
                    <groupId>com.zaxxer</groupId>
                    <artifactId>HikariCP</artifactId>
                </exclusion>
            </exclusions>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-oauth2-resource-server</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-validation</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-actuator</artifactId>
        </dependency>

        <!-- 单库单数据源，MyBatis-Plus 自动装配直接可用。 -->
        <dependency>
            <groupId>com.baomidou</groupId>
            <artifactId>mybatis-plus-spring-boot3-starter</artifactId>
            <version>3.5.8</version>
            <exclusions>
                <exclusion>
                    <groupId>com.zaxxer</groupId>
                    <artifactId>HikariCP</artifactId>
                </exclusion>
            </exclusions>
        </dependency>
        <dependency>
            <groupId>com.alibaba</groupId>
            <artifactId>druid-spring-boot-3-starter</artifactId>
        </dependency>
        <dependency>
            <groupId>com.mysql</groupId>
            <artifactId>mysql-connector-j</artifactId>
            <scope>runtime</scope>
        </dependency>
        <dependency>
            <groupId>org.projectlombok</groupId>
            <artifactId>lombok</artifactId>
            <scope>provided</scope>
        </dependency>

        <dependency>
            <groupId>com.alibaba.cloud</groupId>
            <artifactId>spring-cloud-starter-alibaba-nacos-discovery</artifactId>
        </dependency>
        <dependency>
            <groupId>com.alibaba.cloud</groupId>
            <artifactId>spring-cloud-starter-stream-rocketmq</artifactId>
        </dependency>

        <dependency>
            <groupId>org.springdoc</groupId>
            <artifactId>springdoc-openapi-starter-webmvc-ui</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>

    <build>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
                <version>${spring-boot.version}</version>
            </plugin>
        </plugins>
    </build>
</project>
```

**刻意不引入的依赖**，与 `statistics-service` 对比：

| 依赖 | 为什么不需要 |
|---|---|
| `spring-cloud-starter-openfeign` + `loadbalancer` | 不调用任何其他服务 |
| `user-api` / `order-api` / `product-api` | 审计查询按角色鉴权，不按数据范围过滤，无需解析内部用户主键 |
| `redisson-spring-boot-starter` | 无缓存、无分布式锁 |

---

### 3.3 启动类

`src/main/java/com/hbue/ordering/audit/AuditServiceApplication.java`

```java
package com.hbue.ordering.audit;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 审计服务启动入口。
 *
 * <p>本服务只做三件事：消费 {@code audit-events-v1} 并落库、向系统管理员提供只读查询、
 * 为后续的导出与留存策略预留归属。它不调用任何业务服务，也不参与任何业务事务。</p>
 */
@SpringBootApplication(scanBasePackages = {"com.hbue.ordering.audit", "com.hbue.ordering.common"})
public class AuditServiceApplication {

    public static void main(String[] args) {
        // 每个服务的 MyBatis-Plus 日志按服务名分开落盘。
        System.getProperties().putIfAbsent("JM.LOG.PATH", java.nio.file.Path.of(
                System.getProperty("user.home"), "logs", "order-system", "audit-service").toString());
        SpringApplication.run(AuditServiceApplication.class, args);
    }
}
```

不加 `@EnableFeignClients`，不加 `@EnableScheduling`（当前无定时任务；第 15 节的留存清理落地时再加）。

---

### 3.4 `application.yml`

`src/main/resources/application.yml`

```yaml
server:
  # 9090-9114 已被现网服务占用，9115 为审计服务分配。
  port: ${AUDIT_SERVER_PORT:9115}

mybatis-plus:
  configuration:
    map-underscore-to-camel-case: true

spring:
  config:
    # 审计事件的输出绑定随 common-web 分发（本服务自身也可能记录管理动作）。
    import: classpath:audit-mq.yml
  application:
    name: audit-service

  datasource:
    type: com.alibaba.druid.pool.DruidDataSource
    driver-class-name: com.mysql.cj.jdbc.Driver
    # audit_db 是本服务唯一的库，账号只有 INSERT / SELECT。
    url: ${AUDIT_DB_URL:jdbc:mysql://127.0.0.1:9095/audit_db?useUnicode=true&characterEncoding=utf-8&serverTimezone=Asia/Shanghai}
    username: ${AUDIT_DB_USERNAME:audit_writer}
    password: ${AUDIT_DB_PASSWORD:audit_writer_dev_2026}
    druid:
      # DATETIME 统一按 UTC+8 会话解释，避免容器默认时区让审计时间漂移。
      connection-init-sqls:
        - "SET SESSION time_zone = '+08:00'"
      initial-size: 1
      min-idle: 1
      # 审计写入是低频操作，池子保持小；查询并发也不高。
      max-active: 4
      max-wait: 3000
      validation-query: SELECT 1
      validation-query-timeout: 2
      test-while-idle: true
      test-on-borrow: false
      test-on-return: false
      time-between-eviction-runs-millis: 60000
      min-evictable-idle-time-millis: 300000
      stat-view-servlet:
        enabled: false
      web-stat-filter:
        enabled: false

  data:
    redis:
      # JwtDecoder 校验访问令牌 jti 黑名单。
      host: ${REDIS_HOST:127.0.0.1}
      port: ${REDIS_PORT:9096}
      password: ${REDIS_PASSWORD:order_redis_dev_2026}
      database: 0
      connect-timeout: 2s
      timeout: 2s

  cloud:
    nacos:
      discovery:
        server-addr: ${NACOS_SERVER_ADDR:127.0.0.1:9097}
        username: ${NACOS_USERNAME:nacos}
        password: ${NACOS_PASSWORD:root}

    function:
      definition: auditLogIngest

    stream:
      bindings:
        auditLogIngest-in-0:
          destination: audit-events-v1
          # 消费组必须与 statistics-service 原有的 statistics-audit-v1 区分。
          group: audit-v1
          content-type: application/json
          error-handler-definition: auditLogRetryError
          consumer:
            max-attempts: 1
      rocketmq:
        binder:
          name-server: ${ROCKETMQ_NAMESERVER:127.0.0.1:9876}
        bindings:
          auditLogIngest-in-0:
            consumer:
              # 审计不能在「消费者没起来的这段时间」丢事件，从最早位点补齐。
              consume-from-where: CONSUME_FROM_FIRST_OFFSET
              push:
                orderly: false
                max-reconsume-times: 16

security:
  jwt:
    issuer: ${JWT_ISSUER:http://localhost:9094}
    public-key-location: ${JWT_PUBLIC_KEY_LOCATION:file:/home/user/.config/order-system/keys/jwt-public.pem}
    blacklist-key-prefix: ${JWT_BLACKLIST_KEY_PREFIX:auth:access-token:blacklist:}

management:
  endpoints:
    web:
      exposure:
        include: health,info

springdoc:
  service-title: 审计服务接口文档
  service-description: 管理操作审计流水的只读查询，仅对系统管理员开放。
  gateway-base-url: ${SWAGGER_GATEWAY_BASE_URL:http://localhost:9090}
  gateway-path: /api
```

注意两处合并关系：`audit-mq.yml` 提供的是 `spring.cloud.stream.bindings.auditEvents-out-0`（生产者），本文件提供 `spring.cloud.stream.bindings.auditLogIngest-in-0`（消费者）。两者是同一前缀下的兄弟键，Spring Boot 按 key 深度合并，不会互相覆盖。

---

### 3.5 安全配置

`config/AuditSecurityConfig.java`

与 `StatisticsSecurityConfig` 的差别：**不回查 user-service**。审计查询只判断 `SYSTEM_ADMIN` 角色，不需要把公开 UUID 解析成内部用户主键，因此少一个跨服务依赖和一个故障点。

```java
package com.hbue.ordering.audit.config;

import com.hbue.ordering.audit.security.AuditSecurityErrorHandler;
import com.hbue.ordering.common.redis.RedisOperationsService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ResourceLoader;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

import java.io.InputStream;
import java.security.interfaces.RSAPublicKey;
import java.util.List;
import java.util.Objects;

/**
 * 审计服务资源服务器安全策略。
 *
 * <p>只开放健康检查、接口文档与 /audit/**；/audit/** 内部再由方法级注解限制为系统管理员。</p>
 */
@Configuration
@EnableMethodSecurity
public class AuditSecurityConfig {

    @Bean
    SecurityFilterChain auditSecurity(HttpSecurity http, JwtAuthenticationConverter converter,
                                      AuditSecurityErrorHandler errors) throws Exception {
        return http.csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(form -> form.disable()).httpBasic(basic -> basic.disable())
                .exceptionHandling(handler -> handler.authenticationEntryPoint(errors).accessDeniedHandler(errors))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**",
                                "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers("/audit/**").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(oauth -> oauth.authenticationEntryPoint(errors).accessDeniedHandler(errors)
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(converter)))
                .build();
    }

    @Bean
    JwtAuthenticationConverter auditJwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("roles");
        authorities.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }

    @Bean
    JwtDecoder auditJwtDecoder(ResourceLoader resources,
                               @Value("${security.jwt.public-key-location}") String keyLocation,
                               @Value("${security.jwt.issuer}") String issuer,
                               @Value("${security.jwt.blacklist-key-prefix:auth:access-token:blacklist:}") String blacklistPrefix,
                               RedisOperationsService redis) {
        try (InputStream input = resources.getResource(keyLocation).getInputStream()) {
            RSAPublicKey key = Objects.requireNonNull(RsaKeyConverters.x509().convert(input), "RSA 公钥不能为空");
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(key).build();
            decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
            return token -> {
                Jwt verified = decoder.decode(token);
                if (verified.getId() == null || verified.getId().isBlank()) {
                    throw invalidToken("访问令牌缺少 jti 声明");
                }
                try {
                    if (!Boolean.FALSE.equals(redis.hasKey(blacklistPrefix + verified.getId()))) {
                        throw invalidToken("访问令牌已注销或状态无法确认");
                    }
                } catch (JwtException exception) {
                    throw exception;
                } catch (RuntimeException exception) {
                    throw new JwtException("无法校验访问令牌黑名单", exception);
                }
                return verified;
            };
        } catch (Exception exception) {
            throw new IllegalStateException("读取审计服务 JWT RSA 公钥失败", exception);
        }
    }

    private JwtValidationException invalidToken(String description) {
        return new JwtValidationException(description, List.of(new OAuth2Error("invalid_token", description, null)));
    }
}
```

`AuditSecurityErrorHandler` 从 `statistics-service/security/StatisticsSecurityErrorHandler.java` 复制改名即可，它只负责把 401/403 写成项目统一的 `ApiResponse` 结构。

`common-web` 里的 `JwtUserIdentity` 是 `@Component`，会被组件扫描创建；它的 `identity.user-service-base-url` 有默认值，不配也能启动，且本服务从不调用它。这一点已在 3.4 的配置里体现（没有 `identity` 段）。

---

### 3.6 日志

复制任意服务的 `logback-spring.xml` 四行版（引用 `common-web` 的 `audit-logback.xml`），审计服务自己也会向上报管理动作，通道复用同一份配置。

---

## 4. 数据访问层

### 4.1 分页插件（必须）

`config/MybatisPlusConfig.java`

```java
package com.hbue.ordering.audit.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 插件配置。
 *
 * <p>缺了 PaginationInnerInterceptor，{@code selectPage} 不会报错，而是静默返回全表：
 * 分页 SQL 不拼接 LIMIT，total 也不可信。这是本项目最容易漏的一处配置。</p>
 */
@Configuration(proxyBeanMethods = false)
public class MybatisPlusConfig {

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        return interceptor;
    }
}
```

### 4.2 实体

`model/ManagementAuditLogDO.java`

```java
package com.hbue.ordering.audit.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 审计流水行。
 *
 * <p>字段与表一一对应，不做逻辑删除与自动填充：审计只能追加，且时间以事件携带的
 * occurred_at 为准，不用数据库时钟。</p>
 */
@Data
@TableName("management_audit_log")
public class ManagementAuditLogDO {

    @TableId(type = IdType.AUTO)
    private Long auditId;
    private String eventId;
    private String requestId;
    private LocalDateTime occurredAt;
    private String serviceName;
    private Long actorUserId;
    private String actorRole;
    private String action;
    private String targetType;
    private String targetId;
    private String outcome;
    private String errorCode;
    /** JSON 列，按字符串原样读写。 */
    private String beforeState;
    /** JSON 列，按字符串原样读写。 */
    private String afterState;
    private String clientIp;
    private String userAgent;
}
```

`before_state` / `after_state` 是 MySQL `JSON` 列，用 `String` 读写即可，不引 `JacksonTypeHandler`：审计不做字段级检索，没必要付出反序列化成本。

### 4.3 Mapper

`mapper/ManagementAuditLogMapper.java`

```java
package com.hbue.ordering.audit.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.audit.model.ManagementAuditLogDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

/**
 * 审计流水的数据访问。
 *
 * <p>查询走 {@link BaseMapper} 的条件构造器，只有插入是自定义 SQL——原因是幂等：
 * 消息至少投递一次，重复行必须被唯一索引挡住，而 {@code BaseMapper.insert} 无法把
 * 「唯一键冲突」与其它写库错误区分开。</p>
 *
 * <p>本接口继承的 update / delete 方法在数据库层没有权限，误调用会直接抛
 * {@code SQLSyntaxErrorException}。这是有意保留的纵深防御。</p>
 */
@Mapper
public interface ManagementAuditLogMapper extends BaseMapper<ManagementAuditLogDO> {

    /**
     * 插入一条审计流水；{@code event_id} 冲突时由服务层按幂等跳过。
     *
     * <p>用纯 {@code INSERT} 而非 {@code ON DUPLICATE KEY UPDATE}：后者即使只写
     * {@code audit_id = audit_id}，MySQL 也要求该表 {@code UPDATE} 权限，而账号只有
     * {@code INSERT} / {@code SELECT}，结果就是消费正常但一条都入不了库。</p>
     *
     * @param row 审计行
     * @return 影响行数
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
```

### 4.4 服务实现

`service/impl/AuditLogServiceImpl.java`，与旧实现的对照：

| 旧（`statistics-service` + `JdbcTemplate`） | 新（MP） |
|---|---|
| `INSERT_SQL` 常量，15 个 `?` 按位置绑定 | `insertRow(DO)`，按字段名绑定；唯一键冲突由服务层捕获后跳过 |
| `SELECT_COLUMNS` + 手工 `StringBuilder` 拼 `WHERE` | `LambdaQueryWrapper` 条件构造器 |
| `ROW_MAPPER` 手写 `ResultSet` 取 16 列 | `BaseMapper` 自动映射 |
| `queryForObject` 取 `COUNT(*)` | `selectPage` 一次返回 `records` 与 `total` |
| 单页上限 200 手写 `Math.min` | 保留同样的收敛逻辑（见下） |

查询实现要点：

```java
LambdaQueryWrapper<ManagementAuditLogDO> wrapper = Wrappers.lambdaQuery();
wrapper.ge(from != null, ManagementAuditLogDO::getOccurredAt, from)
       .lt(to != null, ManagementAuditLogDO::getOccurredAt, to)
       .eq(actorUserId != null, ManagementAuditLogDO::getActorUserId, actorUserId)
       .eq(hasText(action), ManagementAuditLogDO::getAction, trim(action))
       .eq(hasText(targetType), ManagementAuditLogDO::getTargetType, trim(targetType))
       .eq(hasText(targetId), ManagementAuditLogDO::getTargetId, trim(targetId))
       .eq(hasText(outcome), ManagementAuditLogDO::getOutcome, upper(trim(outcome)));

if (hasText(keyword)) {
    // 五个字段 OR 模糊，参数用 apply 的 {0} 占位符绑定，不拼字符串。
    String pattern = likePattern(keyword.trim());
    wrapper.and(w -> w.apply("action LIKE {0}", pattern)
            .or().apply("service_name LIKE {0}", pattern)
            .or().apply("target_type LIKE {0}", pattern)
            .or().apply("target_id LIKE {0}", pattern)
            .or().apply("actor_role LIKE {0}", pattern));
}

wrapper.orderByDesc(ManagementAuditLogDO::getOccurredAt)
       .orderByDesc(ManagementAuditLogDO::getAuditId);

Page<ManagementAuditLogDO> page = new Page<>(pageNo, size);
Page<ManagementAuditLogDO> result = mapper.selectPage(page, wrapper);
```

`likePattern` 保留旧实现的通配符转义（`\` `%` `_`），否则用户输入一个 `%` 就会全表匹配。MP 的 `like()` 不做转义，这也是这里用 `apply` 而非 `like` 的原因。

截断逻辑（`cut`）与角色兜底（空值 → `ANONYMOUS`）**从旧实现原样保留**：数据库列宽是硬约束，超长会让整条审计写不进去。

---

## 5. 消费链路

### 5.1 消费者

`messaging/AuditLogMessaging.java`，与旧类逻辑一致，仅改包名与开关属性：

```java
package com.hbue.ordering.audit.messaging;

import com.hbue.ordering.audit.service.AuditLogService;
import com.hbue.ordering.common.web.audit.AuditEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.support.ErrorMessage;

import java.util.function.Consumer;

/**
 * 审计事件消费配置。
 *
 * <p>写入失败时异常交回 Binder，由 RocketMQ 延迟重投；重复消息靠 event_id 唯一索引
 * 幂等跳过，因此重投不会产生重复行。</p>
 */
@Configuration(proxyBeanMethods = false)
public class AuditLogMessaging {

    private final AuditLogService auditLogService;

    public AuditLogMessaging(AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
    }

    @Bean
    public Consumer<AuditEvent> auditLogIngest() {
        return auditLogService::record;
    }

    /**
     * 显式重抛消费错误，避免默认错误通道只记日志就确认消息。
     */
    @Bean
    public Consumer<ErrorMessage> auditLogRetryError() {
        return error -> {
            throw new IllegalStateException("审计事件入库失败，交由 RocketMQ 重试", error.getPayload());
        };
    }
}
```

`AuditEvent` 是 `common-web` 里的记录类型，字段与主题消息体一致，无需额外 DTO。

### 5.2 消费组切换（顺序不可颠倒）

这是整个迁移中唯一有状态的一步。必须按以下顺序：

1. 部署 `audit-service`，**先不启用消费**（临时把 `spring.cloud.function.definition` 留空，或加 `audit.messaging.enabled=false` 开关）。
2. 确认服务健康、Nacos 注册成功。
3. 停掉 `statistics-service` 的审计消费：`statistics.audit-messaging.enabled: false`，重启该服务。
4. 启用 `audit-service` 消费并重启。

**为什么不能反过来**：两个不同的消费组会各自收到一份完整消息，虽然 `event_id` 唯一索引挡住了重复行，但两边都在写、都在报错重试，白烧连接和 Broker 重投配额。先停旧再启新，中间窗口的消息不会丢——新消费组配置了 `CONSUME_FROM_FIRST_OFFSET`，会从最早位点补齐。

**代价**：从最早位点回放意味着 topic 里所有历史消息都会被重新消费一次。它们全部命中唯一索引被跳过，无害，但首次启动会有一段明显的消费高峰。若 topic 已积累很多，可以先记下当前位点，改用 `CONSUME_FROM_LAST_OFFSET` 并手工回填缺失区间——本项目数据量小，直接用 `FIRST_OFFSET` 更省事。

---

## 6. 查询接口

`controller/AdminAuditLogController.java`

路径从 `/statistics/admin/audit-logs` 改为 `/audit/admin/logs`：

```java
@RestController
@RequestMapping("/audit/admin")
public class AdminAuditLogController {

    private final AuditLogService auditLogService;

    public AdminAuditLogController(AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
    }

    /**
     * 分页查询审计流水。
     *
     * <p>只读，且只对系统管理员开放。审计里含全平台账号变更、范围授予与资金操作，
     * 对总经理开放等于给了越权探测地图。</p>
     */
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    @GetMapping("/logs")
    public ApiResponse<AuditLogPageVO> logs(
            @RequestParam(name = "from", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(name = "to", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(name = "actorUserId", required = false) Long actorUserId,
            @RequestParam(name = "action", required = false) String action,
            @RequestParam(name = "targetType", required = false) String targetType,
            @RequestParam(name = "targetId", required = false) String targetId,
            @RequestParam(name = "outcome", required = false) String outcome,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "page", required = false, defaultValue = "1") int page,
            @RequestParam(name = "size", required = false, defaultValue = "20") int size
    ) {
        return ApiResponse.success(auditLogService.query(new AuditLogQuery(
                from, to, actorUserId, action, targetType, targetId, outcome, keyword, page, size)));
    }
}
```

`AuditLogVO` / `AuditLogPageVO` / `AuditLogQuery` 三个类型从 `statistics-service` 直接搬过来，包名改为 `com.hbue.ordering.audit.*`。它们已经是纯记录类型，不需要修改。

---

## 7. 网关与前端

### 7.1 Nacos 路由

编辑 `docs/nacos/gateway-service.yaml`。**文档路由必须放在业务路由之前**，Spring Cloud Gateway 首个匹配生效：

```yaml
            - id: audit-service-docs
              uri: lb://audit-service
              predicates:
                - Path=/api/audit/v3/api-docs
              filters:
                - RewritePath=/api/audit/v3/api-docs, /v3/api-docs

            - id: audit-service
              uri: lb://audit-service
              predicates:
                - Path=/api/audit,/api/audit/**
              filters:
                - StripPrefix=1
```

`StripPrefix=1` 剥离 `/api` 一段，`/api/audit/admin/logs` → `/audit/admin/logs`，与 Controller 的 `@RequestMapping("/audit/admin")` 对上。

### 7.2 网关文档聚合

`gateway-service/src/main/resources/application.yml` 的 `springdoc.swagger-ui.urls` 增加：

```yaml
      - name: audit-service
        url: /api/audit/v3/api-docs
```

### 7.3 前端契约

`oreder_sys_cloud_admin/src/api/audit.ts` 第 74 行：

```ts
// 旧
'/statistics/admin/audit-logs' + toQueryString({...})
// 新
'/audit/admin/logs' + toQueryString({...})
```

只改这一处。页头文案、筛选逻辑、行内展开都不受影响。

不采用「网关路径重写假装路径没变」的做法：重写会让网关配置、接口文档、前端代码三方对不上，后续排障时没有一处能作为事实来源。

---

## 8. `statistics-service` 清理清单

删除以下文件（`statistics-service/src/main/java/com/hbue/ordering/statistics/` 下）：

| 文件 | 去向 |
|---|---|
| `messaging/AuditLogMessaging.java` | 移到 `audit-service` |
| `service/AuditLogService.java` | 移到 `audit-service` |
| `service/impl/AuditLogServiceImpl.java` | 移到 `audit-service`，改为 MP 实现 |
| `controller/AdminAuditLogController.java` | 移到 `audit-service`，改路径 |
| `vo/AuditLogVO.java` | 移到 `audit-service` |
| `vo/AuditLogPageVO.java` | 移到 `audit-service` |
| `model/AuditLogQuery.java` | 移到 `audit-service` |
| `config/AuditDataSourceConfig.java` | **删除，不再需要** |
| `config/AuditDatabaseProperties.java` | **删除，不再需要** |

`application.yml` 删除两段：

```yaml
# 删除：审计库连接（改由 audit-service 持有）
audit:
  datasource:
    url: ...
# 删除：审计事件消费（改由 audit-service 消费）
statistics:
  audit-messaging:
    enabled: true
```

保留 `audit.enabled: true` —— `statistics-service` 自身仍可能执行管理动作并通过 `@Audited` 或 `ManagementAuditLogger` 上报，生产者能力要留着。

`application-statistics-mq.yml` **需要改**（原文档此处判断有误）：它并非只配销量事件，`spring.cloud.function.definition`
里有 `auditLogIngest`，`spring.cloud.stream.bindings` 与 `spring.cloud.stream.rocketmq.bindings` 下各有
`auditLogIngest-in-0` 一段。只删 Java 类而不改这个文件，`function.definition` 仍会引用一个不存在的
`Consumer` Bean，统计服务启动即失败。三处要一起删干净。

清理后验证：`grep -r "audit_db\|auditJdbcTemplate\|AuditLogService" statistics-service/src` 应当无结果。

---

## 9. 数据库与账号

**不需要新建库和表**，`audit_db` 与 `management_audit_log` 已由前面的实现建好：

`docs/database/migrations/audit_db/V1__create_management_audit_log.sql`

需要确认的只有账号与授权：

```sql
SHOW GRANTS FOR 'audit_writer'@'%';
-- 期望：GRANT INSERT, SELECT ON `audit_db`.* TO `audit_writer`@'%'
```

如果之前已按脚本执行过，`audit_writer` 的密码就是 `audit_writer_dev_2026`（脚本里写死的开发密码）。生产环境应改为环境变量注入。

**注意**：拆分后 `statistics_service` 账号不再需要（也不应该拥有）`audit_db` 的任何权限。如果之前为了排查临时授过，应当回收：

```sql
REVOKE ALL PRIVILEGES ON audit_db.* FROM 'statistics_service'@'%';
```

---

## 10. 环境变量

| 变量 | 默认值 | 说明 |
|---|---|---|
| `AUDIT_SERVER_PORT` | `9115` | 服务端口 |
| `AUDIT_DB_URL` | `jdbc:mysql://127.0.0.1:9095/audit_db?...` | 审计库连接串 |
| `AUDIT_DB_USERNAME` | `audit_writer` | 只有 INSERT / SELECT |
| `AUDIT_DB_PASSWORD` | `audit_writer_dev_2026` | 生产必须覆盖 |
| `ROCKETMQ_NAMESERVER` | `127.0.0.1:9876` | 与其余服务一致 |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` | 项目统一默认值 | 令牌黑名单校验 |
| `NACOS_SERVER_ADDR` / `NACOS_USERNAME` / `NACOS_PASSWORD` | 项目统一默认值 | 服务注册 |
| `JWT_PUBLIC_KEY_LOCATION` | `file:/home/user/.config/order-system/keys/jwt-public.pem` | 验签公钥 |
| `JWT_ISSUER` | `http://localhost:9094` | 签发方校验 |

---

## 11. 实施顺序

分五个阶段，每一阶段结束都能独立验证，中途停下不会两头不着地。

### 阶段一：立骨架（不动任何现有代码）

1. 父 pom 加 `audit-service` 模块。
2. 创建 `audit-service` 的 pom、启动类、`application.yml`、日志配置、安全配置、MP 配置。
3. 搬 `AuditLogVO` / `AuditLogPageVO` / `AuditLogQuery` / `AuditLogService` 四个类型（只复制，先不删旧）。
4. 实现 DO、Mapper、`AuditLogServiceImpl`（MP 版）、消费者、Controller。
5. 启动服务，确认 Nacos 注册、健康检查通过。

**此时两套代码并存，但只有 `statistics-service` 在消费，链路行为不变。**

### 阶段二：切消费

按 5.2 的四步执行：停旧消费 → 启新消费 → 验证落库。

### 阶段三：切查询

1. Nacos 增加 `audit-service` 路由并发布。
2. 管理端 `api/audit.ts` 改路径，重启前端。
3. 用 `SYSTEM_ADMIN` 账号打开 `/audit` 页面，确认列表、筛选、行内展开正常。

### 阶段四：删旧代码

按第 8 节清单删除 `statistics-service` 的审计代码与配置，重启验证报表页面不受影响。

**这一步之后回滚成本上升**，但前三阶段都是可逆的。

### 阶段五：收尾

1. 更新 `docs/database/SERVICE_DATABASE_INVENTORY.md`：`audit_db` 的归属方由 `statistics_service` 改为 `audit-service`。
2. 更新 `docs/architecture/api/API_DOCS.md`：接口路径改为 `/audit/admin/logs`。
3. 更新 `oreder_sys_cloud_admin/docs/ADMIN_AUDIT_PLAN.md`：把「不新建服务」的结论改为「已拆为 audit-service」，并记录理由。
4. 更新根 `README.md` 的服务清单与端口表（若有）。

---

## 12. 验证清单

| # | 验证项 | 方法 | 期望 |
|---|---|---|---|
| 1 | 服务注册 | Nacos 控制台服务列表 | 出现 `audit-service`，实例健康 |
| 2 | 健康检查 | `curl localhost:9115/actuator/health` | `{"status":"UP"}` |
| 3 | 消费链路 | 管理端改一个账号状态，5 秒内查库 | 新增一行，`service_name=user-service` |
| 4 | 幂等 | 手工向 `audit-events-v1` 重发同一 `event_id` | 表行数不变 |
| 5 | 只追加 | 用 `audit_writer` 执行 `DELETE FROM management_audit_log` | 报错 `command denied` |
| 6 | 查询鉴权 | 无 token 访问 `/api/audit/admin/logs` | 401 |
| 7 | 角色门禁 | 用总经理 token 访问 | 403 |
| 8 | 正常查询 | 用 `SYSTEM_ADMIN` token 访问 | 200，`records` 按时间倒序 |
| 9 | 分页真实生效 | 请求 `size=5`，看返回条数与 `total` | `records.length <= 5`，`total` 为真实总数 |
| 10 | 关键词转义 | `keyword=%` | 不返回全表 |
| 11 | 网关路径 | `curl gateway:9090/api/audit/admin/logs` | 转发成功，非 404 |
| 12 | 文档聚合 | 打开网关 Swagger UI | 下拉框含 `audit-service` |
| 13 | 旧链路已停 | `statistics-service` 日志 | 无审计消费记录；`audit_db` 无由它写入的行 |
| 14 | 报表不受影响 | 打开管理端统计页 | 数据正常，无 Mapper 异常 |

第 9 项是专门为「分页插件漏配」设计的：漏配时接口不报错，只是把全表返回，`total` 也不可信。

---

## 13. 回滚

| 停在 | 回滚动作 | 成本 |
|---|---|---|
| 阶段一后 | 停 `audit-service`，删模块 | 低 |
| 阶段二后 | `statistics.audit-messaging.enabled` 改回 `true`，重启统计服务；停 `audit-service` | 低，中间消息由 `CONSUME_FROM_FIRST_OFFSET` 补齐 |
| 阶段三后 | 前端路径改回，Nacos 路由删除 | 低 |
| 阶段四后 | `git revert` 清理提交，并重新启用统计侧消费 | 中，需重新部署两个服务 |

阶段二到阶段四之间，**两套消费不能同时启用**。回滚时务必先确认旧消费者确实停掉，再启新的。

---

## 14. 风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| MP 分页插件漏配 | `selectPage` 静默返回全表，接口看着正常 | 第 4.1 节显式配置 + 验证清单第 9 项 |
| 消费组重叠 | 两边重复写，唯一索引挡住但浪费资源 | 5.2 规定「先停旧再启新」，不允许并行 |
| 从最早位点回放 | 首次启动消费高峰 | 数据量小可接受；量大时改 `LAST_OFFSET` + 手工回填 |
| `BaseMapper` 暴露 update/delete | 代码误用 | 数据库账号无权限，抛错即暴露；这是隔离的价值而非缺陷 |
| 网关路由顺序错 | `/api/audit/v3/api-docs` 被业务路由吃掉，返回 404 | 文档路由必须写在业务路由之前 |
| RSA 公钥路径在本机不存在 | 服务启动失败 | 与其余服务一致，属于既有环境前置条件 |
| `audit_writer` 密码写死在脚本 | 生产泄露 | 本轮不改脚本；上线前统一走环境变量（已知技术债） |

---

## 15. 拆分之后的演进

拆分的正当性来自「审计是一个独立域」，而不是「它有一张表」。因此这个服务必须逐步承接下列能力，否则本次拆分在工程上不划算：

| 优先级 | 能力 | 说明 |
|---|---|---|
| 高 | 导出 CSV | 上限 5000 行，**导出动作本身写一条 `AUDIT_EXPORT` 审计** |
| 高 | 留存期清理 | 需要单独的高权限账号或 DBA 定时任务，不能用 `audit_writer` |
| 中 | 哈希链防篡改 | 每行存前一行哈希，用于证明流水未被改动 |
| 中 | 异常登录告警 | 依赖登录留痕先落地（见审计方案的待拍板项） |
| 低 | 对接外部审计平台 | 前提是审计量增长到需要独立存储引擎 |

前两项做完，这个服务才真正具备「独立演进」的理由。

---

## 16. 实施记录（2026-12-01）

### 16.1 已完成

| 项 | 结果 |
|---|---|
| 新模块 | `audit-service`：父 pom 已加模块；14 个 Java 文件 + `application.yml` + `logback-spring.xml` + `README.md` |
| 数据访问 | `ManagementAuditLogDO`、`ManagementAuditLogMapper`（`BaseMapper` + 1 条幂等插入 SQL）、`MybatisPlusConfig` 分页拦截器 |
| 查询 | `AuditLogServiceImpl` 用 `LambdaQueryWrapper` 重写，关键词走 `apply` + 转义，`selectPage` 一次取记录与总数 |
| 消费 | `AuditLogMessaging`：`auditLogIngest` + 显式重抛的 `auditLogRetryError` |
| 清理 | `statistics-service` 删除 9 个审计文件；`application.yml` 删 `audit.datasource` 与 `statistics.audit-messaging`；`application-statistics-mq.yml` 删审计函数与绑定 |
| 网关 | `docs/nacos/gateway-service.yaml` 加 `audit-service-docs` 与 `audit-service` 两条路由；`gateway-service` 的 `springdoc.swagger-ui.urls` 加一项 |
| 前端 | `oreder_sys_cloud_admin/src/api/audit.ts` 路径改为 `/audit/admin/logs` |
| 文档 | `SERVICE_DATABASE_INVENTORY.md`（归属方与账号说明）、`API_DOCS.md`（路径与链路）、`ADMIN_AUDIT_PLAN.md`（结论变更）、根 `README.md`（服务清单 16→17） |
| 部署 | `docker-compose.yml` 的 `rocketmq-init` 补建 `audit-events-v1` |

### 16.2 与原方案的偏差（实施时才发现的问题）

1. **`application-statistics-mq.yml` 必须改**。原文判断「它只配置销量事件的两个消费者」有误，实际 `function.definition`
   与两处 bindings 都含 `auditLogIngest`；只删 Java 类会让统计服务启动时找不到函数而失败。已按 §8 修正文档并落地。
2. **`audit-events-v1` 必须手工建主题**。`docker/rocketmq/broker.conf` 里 `autoCreateTopicEnable=false`，
   生产者发送不存在的主题会失败。已在 `rocketmq-init` 的 topic 列表中加入该主题——这一步不做，整条审计链在
   MQ 侧就是断的，而且只在真正发生管理动作时才暴露。
3. **启动类补了 `@EnableDiscoveryClient` 与 `@MapperScan`**，与 `file-service` 等既有服务保持一致；
   文档 3.3 的版本只依赖自动装配，注册与 Mapper 扫描在运行时依赖更多隐式条件。
4. **切换开关改成环境变量**。§5.2 要求「先部署不启用消费」，落到 `spring.cloud.function.definition: ${AUDIT_CONSUMER_DEFINITION:auditLogIngest}`，
   切换期把该变量置空即可，无需改代码重新打包。

### 16.3 验证情况（如实记录）

- **已做**：`javac` 离线编译 `audit-service`（18 个 class，含内部类）与 `statistics-service`，均通过；`grep` 确认
  `statistics-service` 内无 `AuditLogService`、`auditJdbcTemplate`、`AuditDatabaseProperties`、`AuditDataSourceConfig` 残留引用。
  编译时发现 `common-web/target/classes` 落后于源码（缺 `AuditEvent` 等 v2 类），故改用 `-sourcepath` 按源码编译验证。
- **未做**：§12 的 14 项运行期验证需要 Nacos、RocketMQ、MySQL、Redis 与 RSA 公钥就位，且按项目约定不得运行 Maven，
  因此本轮只做静态验证。启动服务后应逐项补验，其中第 9 项（`size=5` 看 `records.length` 与 `total`）是分页插件是否生效的唯一判据。

### 16.4 上线前必须执行

1. 在开发库执行 `docs/database/migrations/audit_db/V1__create_management_audit_log.sql`（建库、建 `audit_writer`、授 `INSERT`/`SELECT`）。
2. 重建或重启 RocketMQ 并确认 `audit-events-v1` 存在（`mqadmin topicList`）。
3. 按 §5.2 顺序：先部署 audit-service（`AUDIT_CONSUMER_DEFINITION` 置空）→ 确认健康与注册 → 停统计侧消费（本次已随代码删除，
   若是灰度环境需回退该提交或把 `function.definition` 只留销量两个函数）→ 启用 audit-service 消费。**两套消费不允许同时开**。
4. 回收历史环境里可能授给 `statistics_service` 的 `audit_db` 权限。

### 16.5 2026-12-03 日志与埋点改造补充

- **投递改为异步**：`AuditPublisher` 使用单线程 + 2048 有界队列，业务线程只入队。原因是
  `send-msg-timeout: 3000` 且 `send-type: Sync`，Broker 不可用时同步发送会让登录、下单多等 3 秒。
  队列满时丢弃入库路径并写 `AUDIT_TRANSPORT`，本地审计文件仍保留。
- **失败可判断**：投递失败写 `AUDIT_TRANSPORT`（含 `eventId/action/targetType`）并在审计文件写
  `audit-undelivered`；消费失败在 `audit-service` 打 ERROR 后抛回 Binder，重试耗尽进 `%DLQ%audit-v1`。
- **运行期语义**：MQ 不可用时，本地审计文件有完整行、`audit_db` 缺行。排障时先看审计文件是否出现
  `audit-undelivered`，再看 `mqadmin consumerProgress -g audit-v1` 与死信主题，不要直接判定为「审计没记」。
- **串联标识**：网关生成 `X-Request-Id` 并经 Feign 透传，审计行 `request_id` 与业务日志 `[requestId]` 同值；
  `@Audited` 注解路径默认只记结果快照，需要变更前值时显式配置 `before`。

### 16.6 2026-12-03 指标、导出与归档补充

- **导出接口**：`GET /audit/admin/logs/export`，`SYSTEM_ADMIN` 专属，与列表查询共用同一套筛选条件
  （`conditionWrapper` 抽取后两处复用，避免导出和页面看到的结果不一致）。上限 5000 条，超出返回 409
  并提示缩小时间范围——不静默截断，否则用户会以为导全了。CSV 带 UTF-8 BOM 与 CRLF，Excel 直接打开不乱码。
- **导出同样脱敏**：`AuditLogServiceImpl#toVO` 对 `before_state`/`after_state` 调用
  `AuditMasker.maskJson` 再输出。写入侧脱敏只覆盖改造之后的行，历史行仍是明文；若只在页面脱敏，
  导出就会成为绕过通道。
- **导出留痕**：接口标注 `@Audited(action = "AUDIT_EXPORT", snapshot = false)`。导出是把审计搬出系统，
  这个动作本身必须被审计。
- **投递指标**：`audit.publish.success/failure/rejected/unavailable` 与 `audit.publish.queue.depth`
  由 `AuditPublisher` 注册，`/actuator/metrics/` 可读。消费侧（本服务）暂未加指标，重试耗尽由
  `AuditLogMessaging` 的 ERROR 日志与 `%DLQ%audit-v1` 反映。
- **归档不在本服务内**：`audit_writer` 只有 `INSERT`/`SELECT`，删不了审计，这是 V1 迁移的设计前提。
  归档由 `tools/archive-audit-logs.py` 用独立高权账号在库外执行，先导出 gzip CSV 并复核 sha256 与行数，
  再按 5000 行分批删除，并把 `AUDIT_ARCHIVE` 写回本表留痕。180 天为保留期。

### 16.7 写接口全量覆盖（兜底切面）

- **动机**：对账 85 个控制器、151 个写接口后发现，逐个加 `@Audited` 会漏掉敏感平行路径
  （典型是「支付密码找回确认」能改支付密码却无审计）与钱包充值等资金入口。安全要求不能依赖
  「开发者记得加注解」。
- **实现**：`common-web` 新增 `WriteAuditCoverageAspect`，切入所有 `*Controller` 方法，
  对未被 `@Audited` 或 `@AuditCoverageExempt` 标注的写接口自动记录成功/失败各一条。
  对账结果：151 = 47 显式 + 12 豁免 + 92 兜底，无遗漏。
- **动作码推导**：类名去 `Controller` 与 `Administration/Internal/Management/Admin` 噪音词，
  方法名驼峰拆词，下划线连接转大写。例：`CartController#addItem` → `CART_ADD_ITEM`。
  新增写接口自动获得审计，不需要同步改动作码表。
- **豁免**：登录、登出、订单状态推进、支付通知、退款执行、角色/范围/状态、全量强制下线、头像昵称重置
  共 12 个接口在 Service 层已有更准确的前后状态记录，控制器方法标注 `@AuditCoverageExempt` 避免重复。
  会话治理中的**单设备下线**不属于豁免：控制器显式标注 `USER_SESSION_REVOKE_DEVICE`，
  它改变会话状态但没有现成的 Service 层前后值可记。
- **容量风险**：全部写接口纳入后事件量显著上升（购物车、收藏、通知已读、聊天等高频操作）。
  队列满时 `audit.publish.rejected` 增长、入库路径丢事件，本地审计文件仍完整。压测若确认撑不住，
  应在切面内按动作码白名单采样，而不是关闭切面。

## 附录 A：文件清单

### 新增（`order_system_cloud`）

```
audit-service/
├── pom.xml
└── src/main/
    ├── java/com/hbue/ordering/audit/
    │   ├── AuditServiceApplication.java
    │   ├── config/
    │   │   ├── AuditSecurityConfig.java
    │   │   └── MybatisPlusConfig.java
    │   ├── controller/AdminAuditLogController.java
    │   ├── mapper/ManagementAuditLogMapper.java
    │   ├── messaging/AuditLogMessaging.java
    │   ├── model/
    │   │   ├── ManagementAuditLogDO.java
    │   │   └── AuditLogQuery.java
    │   ├── security/AuditSecurityErrorHandler.java
    │   ├── service/
    │   │   ├── AuditLogService.java
    │   │   └── impl/AuditLogServiceImpl.java
    │   └── vo/
    │       ├── AuditLogVO.java
    │       └── AuditLogPageVO.java
    └── resources/
        ├── application.yml
        └── logback-spring.xml
```

另有 `audit-service/README.md`（模块说明与演进方向）。

### 修改

| 文件 | 改动 |
|---|---|
| `pom.xml` | modules 加 `audit-service` |
| `docs/nacos/gateway-service.yaml` | 加两条路由 |
| `gateway-service/src/main/resources/application.yml` | swagger urls 加一项 |
| `statistics-service/src/main/resources/application.yml` | 删 audit 数据源与消费开关 |
| `statistics-service/src/main/resources/application-statistics-mq.yml` | 删 `auditLogIngest` 函数与两处绑定 |
| `docker-compose.yml` | `rocketmq-init` 补建 `audit-events-v1` |
| `.env.example` | 补 `AUDIT_SERVER_PORT` / `AUDIT_DB_USERNAME` / `AUDIT_DB_PASSWORD` |
| `oreder_sys_cloud_admin/src/api/audit.ts` | 路径改为 `/audit/admin/logs` |
| `docs/database/SERVICE_DATABASE_INVENTORY.md` | audit_db 归属方改为 audit-service |
| `docs/architecture/api/API_DOCS.md` | 接口路径更新 |
| `oreder_sys_cloud_admin/docs/ADMIN_AUDIT_PLAN.md` | 结论由「不新建服务」改为「已拆分」 |
| `README.md` | 服务清单 16→17，补 audit-service 行 |

### 删除（`statistics-service`）

见第 8 节清单，共 9 个文件。
