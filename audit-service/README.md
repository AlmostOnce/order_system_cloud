# audit-service 审计服务

> 管理操作审计流水的唯一归属方：消费 RocketMQ 主题 `audit-events-v1` 写入 `audit_db.management_audit_log`，并向系统管理员提供只读查询。默认端口 `9115`，消费组 `audit-v1`，全平台唯一持有 `audit_db` 连接（账号 `audit_writer` 只授 `INSERT` / `SELECT`）。

## 模块定位与职责边界

- **审计事实的唯一落点**：各业务服务通过 `@Audited` 或 `ManagementAuditLogger` 产生事件，经 `AuditPublisher` 投到 `audit-events-v1`，本服务是唯一消费者。
- **只追加**：代码不提供修改与删除能力，数据库账号也没有 `UPDATE` / `DELETE` 权限；重复投递靠 `event_id` 唯一索引配合服务层捕获唯一键冲突静默跳过。刻意不用 `ON DUPLICATE KEY UPDATE`——MySQL 对该子句要求 `UPDATE` 权限，一旦依赖它，写入会全部以 `UPDATE command denied` 失败。
- **运行前置条件**：`audit-events-v1` 主题必须已存在。Broker 配置为 `autoCreateTopicEnable=false`，主题由 `docker-compose.yml` 的 `rocketmq-init` 创建；跳过初始化直接启动时，生产侧会持续报 `No route info of this topic`，事件只留在本地审计文件、一条都入不了库。
- **只对外提供查询**：`GET /audit/admin/logs`，仅 `SYSTEM_ADMIN`。审计含全平台账号变更、范围授予与资金操作，对总经理开放等于给了越权探测地图。
- **不调用任何业务服务**：查询按角色鉴权而非数据范围过滤，因此不需要把令牌里的公开 UUID 解析成内部用户主键，也就不依赖 user-api、不用 Feign。

## 技术栈与运行参数

| 类别 | 内容 |
|---|---|
| 框架 | Spring Boot Web / Security / OAuth2 Resource Server（jose）、Actuator |
| 微服务 | Nacos Discovery、Spring Cloud Stream RocketMQ |
| 数据 | MyBatis-Plus 3.5.8（1 张表，仅 1 条自定义插入 SQL）、Druid、MySQL `audit_db`（默认 `127.0.0.1:9095`） |

- 端口 `9115`（9090–9114 已被现网服务占用）。
- 单库单数据源，MyBatis-Plus 自动装配直接可用；必须显式注册 `PaginationInnerInterceptor`，否则 `selectPage` 不报错但静默返回全表。
- 消费从最早位点开始（`CONSUME_FROM_FIRST_OFFSET`）：消费者没起来的这段时间也不能丢事件。历史消息重放全部命中唯一索引被跳过。
- 会话时区 `+08:00`；`size` 服务端上限 200。
- 切换期开关：`AUDIT_CONSUMER_DEFINITION` 置空可让本服务暂不绑定消费者，用于「先部署再切消费」，避免与旧消费组并行。

## 代码结构与分层

| 类 | 职责 |
|---|---|
| `AuditLogMessaging` | `auditLogIngest` 消费者 + 显式重抛错误的 `auditLogRetryError` |
| `AdminAuditLogController` | 管理端只读查询端点 `/audit/admin/logs` |
| `AuditLogService` / `AuditLogServiceImpl` | 落库（截断 + JSON 快照）与分页查询（条件构造器 + 关键词转义） |
| `ManagementAuditLogMapper` | `BaseMapper` 查询 + 幂等插入 SQL |
| `ManagementAuditLogDO` | 表映射；不配逻辑删除与自动填充 |
| `AuditSecurityConfig` | RSA 验签 + issuer + jti 黑名单校验，`/audit/**` 需登录 |
| `MybatisPlusConfig` | 分页拦截器 |

## 数据表与账号

| 项 | 内容 |
|---|---|
| 表 | `management_audit_log`（`event_id` 唯一索引） |
| 迁移脚本 | `docs/database/migrations/audit_db/V1__create_management_audit_log.sql` |
| 账号 | `audit_writer`，只授 `INSERT` / `SELECT` |

`statistics-service` 自 2026-12-01 拆分后不再持有 `audit_db` 的任何权限；若历史环境里曾临时授权，应执行
`REVOKE ALL PRIVILEGES ON audit_db.* FROM 'statistics_service'@'%'`。

## 演进方向

拆分的正当性来自「审计是独立域」，后续应按优先级承接：导出 CSV（导出动作本身写一条 `AUDIT_EXPORT` 审计）、留存期清理（需高权限账号或 DBA 定时任务，不能用 `audit_writer`）、哈希链防篡改、异常登录告警。
