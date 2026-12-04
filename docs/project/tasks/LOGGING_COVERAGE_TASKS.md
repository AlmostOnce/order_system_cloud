# 日志与埋点覆盖改造清单

| 项 | 内容 |
|---|---|
| 编写日期 | 2026-12-03 |
| 依据 | `2026-12-03` 覆盖度检查（静态检查 + `logs/audit/user-service-audit.log` 取证） |
| 目标 | 让审计链路真正可用，补齐身份、资金、管理配置类埋点，并让日志可按 requestId 串联 |
| 约束 | 不引入集中式日志平台；不改动业务语义；审计失败不得影响业务；不执行 Maven（按 `AGENTS.md`） |

## 0. 现状结论

1. 审计只覆盖「管理侧写操作」的约 45 个动作，商品/优惠券/工单/评价域基本齐全。
2. 审计入库链路在本机实测未通：11 条事件全部 `audit-undelivered`，`audit-service` 全模块 0 条日志语句，失败无告警、无死信监控。
3. 登录、改密、换绑邮箱、支付成功、退款执行等安全与资金动作既无审计也无日志。
4. 网关不注入 `X-Request-Id`、Feign 不传递、日志 pattern 不含该字段，跨服务无法串联。
5. 业务日志只进控制台，无文件、无轮转；容器 `json-file` 未设上限。

## 实施状态（2026-12-03）

P0、P1、P2 的代码改造全部完成。Java 侧改动通过离线 `javac`（JDK 25）编译校验，管理端通过
`vue-tsc --build` 类型检查、`vitest`（39 个用例）与 `oxlint`；按 `AGENTS.md` 未执行 Maven、
未启动服务，运行期验收仍待环境就绪。

### 已完成（P0/P1）

| 项 | 落地位置 | 说明 |
|---|---|---|
| 投递失败可定位 | `AuditPublisher` | 告警带 `eventId/service/action/targetType`；缺 binder 告警按 60 秒节流，不再只提示一次 |
| 投递不阻塞业务 | `AuditPublisher` | 单线程 + 2048 有界队列异步发送，队列满丢弃入库路径并告警；`@PreDestroy` 最多等 3 秒排空 |
| 消费侧可观测 | `AuditLogServiceImpl` | 新增 Logger：入库 DEBUG、幂等跳过 DEBUG、写库异常 ERROR 后原样抛出；缺 `eventId` 直接丢弃 |
| 消费失败留痕 | `AuditLogMessaging` | 抛回 Binder 前 ERROR 打印 `eventId/action/service/targetType`，并从原始消息还原事件 |
| 登录/登出审计 | `AuthServiceImpl` | 锁定、密码错误、成功、登出四类；失败场景匿名、账号掩码；setter 注入 + 空值保护，未改构造签名 |
| 账号安全事件 | 5 个 Controller | 改密、支付密码、换邮箱、注销提交、注销撤回，均 `snapshot = false` |
| 资金事件 | `PaymentServiceImpl`、`PaymentRefundServiceImpl` | 支付成功 1 处、通知拒绝 4 处；退款成功与三类失败；回调无认证上下文，手动传入支付单用户 ID |
| 词库与文件 | `NicknameBlacklistAdministrationController`、`FileController` | 词库增/启停/删 3 个动作；文件删除限定 `SYSTEM_ADMIN` |
| requestId 串联 | 网关 `RequestIdGlobalFilter`、`RequestIdFeignInterceptor`、`TraceFeignConfiguration`、nginx、logback | 网关生成并回显，Feign 透传，日志 pattern 统一带 `[%X{requestId:-}]` |
| 日志落盘 | `audit-logback.xml`、15 个服务与网关、审计服务 logback、compose | 新增 `SERVICE_FILE`（50MB/30 天/5GB）；网关独立配置同步；compose 限制 `json-file` 为 50m×5 并挂载 `logs/gateway` |
| 字段级脱敏 | 新增 `AuditMasker` | 递归按字段名脱敏密码、令牌、邮箱等；注解采集与手工记录共用同一入口 |
| before 能力 | `Audited#before`、`AuditAspect#evaluate` | 注解新增可选 SpEL，支持把入参中的旧值写入 `before_state` |

### 已完成（P2）

| 项 | 落地位置 | 说明 |
|---|---|---|
| P2-1 投递指标 | `common-web/pom.xml`、`AuditPublisher`、14 个服务 `application.yml` | 注册 `audit.publish.success/failure/rejected/unavailable` 四个计数与 `audit.publish.queue.depth` 队列深度；`MeterRegistry` 走 `ObjectProvider`，缺失时全部退化为空操作；端点暴露补 `metrics` |
| P2-2 归档脚本 | 新增 `tools/archive-audit-logs.py` | 按 180 天导出 gzip CSV 并复核行数与 sha256，再分批删除；默认只导出不删，`--apply` 才删；拒绝以 `audit_writer` 身份运行；归档动作本身写 `AUDIT_ARCHIVE` 留痕 |
| P2-3 审计导出 | `audit-service` + 管理端 5 个文件 | `GET /audit/admin/logs/export` 上限 5000 条、超限 409；CSV 带 BOM；导出前按 `AuditMasker` 再脱敏一次，避免「页面看不到但导出能看到」；`AUDIT_EXPORT` 留痕 |
| P2-4 异步验收 | `docs/operations/tracing/SKYWALKING_TRACING.md` §4 | 拆成同步链路、异步边界、审计串联三条验收路径；明确「未验收前不宣称全链路追踪」，并说明审计关联靠 `request_id`/`event_id` 而非 APM |

### 全量覆盖补齐（2026-12-03 12:08，2026-12-04 复核）

对账 85 个控制器、151 个写接口后确认：逐个加注解的方式漏掉了「支付密码找回确认」这条能改支付密码的平行路径，
以及钱包充值、退款申请等资金入口。改为在 common-web 增加**兜底切面**，凡是未被显式审计的写接口自动补记，
从「靠人记得加注解」变成「默认覆盖、显式豁免」。

2026-12-04 复核（代码现状）：96 个控制器、168 个写接口，全部落在兜底切面范围内；
其中 14 个接口标注 `AuditCoverageExempt` 并确有 Service 层记录点（逐个核对动作码均存在），
其余 154 个由兜底切面记录。`@Audited` 注解当前没有实际使用点，注解采集路径保留但未启用。
14 个服务的 `scanBasePackages` 均覆盖 `com.hbue.ordering.common`，切面在每个服务内都会生效。

| 项 | 落地位置 | 说明 |
|---|---|---|
| 兜底切面 | 新增 `WriteAuditCoverageAspect.java` | 切入所有 `*Controller` 方法，识别四个写映射注解，成功与失败各记一条；动作码由类名+方法名推导 |
| 豁免标记 | 新增 `AuditCoverageExempt.java` | 已有 Service 层审计的 12 个接口显式标注，避免同一次操作记两条 |
| 豁免接口 | auth/order/payment/user 共 9 个控制器、14 个接口 | 登录、登出、订单状态推进、支付通知、退款执行、角色/范围/状态、全量强制下线、头像昵称重置；单设备下线走显式审计 `USER_SESSION_REVOKE_DEVICE` |

已知边界（不属于缺陷，但需要知道）：

- 只覆盖 HTTP 写接口。定时任务与 MQ 消费者触发的状态变更（订单超时取消、优惠券过期、评论孤儿清理等）没有审计，
  这类动作没有操作者，若将来要留痕应按 `actorRole=SYSTEM` 单独设计。
- 内部 Feign 接口同样会被兜底切面记录，但调用方没有用户令牌，`actor_user_id` 为空、`actor_role=ANONYMOUS`。
- `target_id` 由兜底切面按参数名启发式挑选（含 id/uuid/key/no 的标量），不是每个接口都能取到。
- 只读 GET 接口不审计，这是设计口径：审计记录「谁改了什么」，不记录浏览行为。

### 与计划的偏差

| 项 | 偏差 | 原因 |
|---|---|---|
| P0-1.5 死信巡检 | 未实现定时任务 | `DefaultMQAdminExt` 位于 `rocketmq-tools`，本地仓库无该依赖，新增需联网构建且无法离线编译校验。改为以消费失败 ERROR 日志作为告警锚点，运维用 `mqadmin consumerProgress -g audit-v1` 巡检 `%DLQ%audit-v1` |
| P0-2 投递方式 | 由同步改为异步 | 原计划在业务线程同步发送；本机 Broker 未通时会等满 3 秒超时，登录/下单会被直接拖慢。审计是旁路，不能传导基础设施故障 |
| P1-3.1 before | 只提供能力，未配置到具体动作 | 现有动作没有可直接引用的「旧值入参」，强行配置会让 `before` 变成猜测值；待有明确旧值参数时再启用 |
| P2-1 指标命名 | 用四个独立指标名，不用 `result` 标签 | 与计划写的「失败原因作 tag」有出入：失败原因（`broker 未确认接收` / 异常类名）是无限集合，做成 tag 会让时序基数失控。改为固定四种结果各一个计数器，失败原因仍留在 `AUDIT_TRANSPORT` 日志里 |
| P2-2 归档账号 | 新增独立高权账号，不复用现有账号 | `audit_writer` 只有 `INSERT`/`SELECT`，这是「写审计的账号不能删审计」的设计前提。脚本显式拒绝以该身份运行，归档必须另建具备 `DELETE` 的账号 |
| P2-4 异步验收 | 只补验收方法与判定标准，未执行 | 验收需要 SkyWalking 后端与服务同时运行；本轮按约束未启动服务。文档把「未验收」写成明确状态，而不是默认它已通 |

### 遗留与注意

- 审计入库链路已于 2026-12-04 打通并验证：两个独立故障叠加导致此前 0 行。
  其一，Broker `autoCreateTopicEnable=false`，运行中的 Broker 没有 `audit-events-v1`（`rocketmq-init`
  是后加的，现网栈未重跑），生产侧持续 `No route info of this topic`，事件只留在本地审计文件；
  其二，消费侧插入用了 `ON DUPLICATE KEY UPDATE audit_id = audit_id`，而 `audit_writer` 只有
  `INSERT`/`SELECT`，每条都报 `UPDATE command denied`，无限重投。修复：手工补建主题（后续由
  `rocketmq-init` 保证），Mapper 改为纯 `INSERT`，服务层捕获唯一键冲突实现幂等。
  验证结果：一次内部接口调用产生 `ACCOUNT_ACTIVATION_VERIFY` 失败事件并成功入库。
  待办：重建并重启 audit-service 后撤销验证期临时授予的 `UPDATE` 权限。
- 登录审计的 `target_id` 是掩码账号（如 `a***@example.com`），不是用户主键；成功登录的用户身份在 `actor_user_id`。
- `@Audited` 的 `before_state` 仅在显式配置 `before` 时才有值，其余动作仍为空。
- 审计查询、统计报表查询、文件封禁不单独审计（计划中已明确不做）。
- 归档脚本的冷备目录 `backup/audit-archive/` 需纳入备份策略：一旦执行 `--apply`，数据库里那部分
  流水只剩这份 gzip 可恢复。该目录已加入 `.gitignore`（冷备含全量审计流水与用户标识，不能入库），
  因此它不会随代码一起被备份，需要单独安排异地存放。

### 变更文件

`common-web`：`audit/AuditPublisher.java`、`audit/AuditAspect.java`、`audit/AuditMasker.java`（新增）、`audit/AuditCoverageExempt.java`（新增）、`audit/WriteAuditCoverageAspect.java`（新增）、`audit/ManagementAuditLogger.java`、`audit/Audited.java`、`trace/RequestIdFeignInterceptor.java`（新增）、`trace/TraceFeignConfiguration.java`（新增）、`resources/audit-logback.xml`、`pom.xml`（加 `micrometer-core`，provided）

`gateway-service`：`filter/RequestIdGlobalFilter.java`（新增）、`resources/logback-spring.xml`

`audit-service`：`service/AuditLogService.java`、`service/impl/AuditLogServiceImpl.java`、`messaging/AuditLogMessaging.java`、`support/AuditCsvFormatter.java`（新增）、`controller/AdminAuditLogController.java`、`resources/logback-spring.xml`、`resources/application.yml`

`auth-service`：`service/impl/AuthServiceImpl.java`

`payment-service`：`service/impl/PaymentServiceImpl.java`、`service/impl/PaymentRefundServiceImpl.java`

`user-service`：`controller/UserPasswordController.java`、`UserBalanceController.java`、`UserEmailController.java`、`AccountDeletionController.java`、`NicknameBlacklistAdministrationController.java`、`UserRoleAdministrationController.java`、`UserScopeAdministrationController.java`、`UserStatusAdministrationController.java`、`UserSessionAdministrationController.java`、`UserModerationAdministrationController.java`

`file-service`：`controller/FileController.java`

`auth-service`：`controller/AuthController.java`（豁免标记）

`order-service`：`controller/OrderController.java`（豁免标记）

`payment-service`：`controller/PaymentNotifyController.java`、`PaymentRefundInternalController.java`（豁免标记）

`部署`：`docker-compose.yml`、`docker/nginx/default.conf.template`、`.gitignore`

`配置`：14 个服务的 `resources/application.yml`（端点暴露补 `metrics`）

`运维脚本`：`tools/archive-audit-logs.py`（新增）

`文档`：`docs/services/audit/AUDIT_SERVICE_IMPL.md`、`docs/operations/tracing/SKYWALKING_TRACING.md`、本文件

`管理端（oreder_sys_cloud_admin）`：`src/auth/http.ts`（`requestBlob`/`parseFilename`）、`src/auth/session.ts`（`download`）、`src/api/http.ts`（`apiDownload`）、`src/api/audit.ts`（`exportAuditLogs`）、`src/pages/audit/AuditLogView.vue`（导出按钮与 `exportCsv`）

`日志配置`：其余 14 个服务的 `resources/logback-spring.xml`（仅 root 增加 `SERVICE_FILE`）

## 1. P0：链路可用性（不做完，后面的埋点都是白记）

### P0-1 审计事件送达与可观测

| 编号 | 改动 | 文件 | 具体做法 |
|---|---|---|---|
| P0-1.1 | 定位投递失败原因 | 运维动作 | 确认 RocketMQ 已启动、`ROCKETMQ_NAMESERVER` 可达、`audit-events-v1` 主题存在且 ACL 允许 `*-audit-v1` 生产组写入。当前 `StreamBridge.send` 返回 `false`，说明 Broker 未确认，不是序列化问题 |
| P0-1.2 | 失败日志带上下文 | `common-web/.../audit/AuditPublisher.java` | `degrade()` 的 `TRANSPORT_LOG.warn` 增加 `eventId`、`serviceName`、`targetType`；`publish()` 中 `bridge == null` 分支改为每次 WARN 首条 + 之后按分钟节流，不能只告警一次就静默 |
| P0-1.3 | 消费侧补日志 | `audit-service/.../service/impl/AuditLogServiceImpl.java` | `record()` 成功打 DEBUG（eventId/action）、幂等命中打 DEBUG（eventId）、写库异常打 ERROR 后原样抛出；本类目前无 Logger，需新增 |
| P0-1.4 | 消费失败留痕 | `audit-service/.../messaging/AuditLogMessaging.java` | `auditLogRetryError` 在抛异常前 `ERROR` 打印 `eventId`、`action`、异常摘要；否则 16 次重试耗尽进 `%DLQ%audit-v1` 时线上完全无感 |
| P0-1.5 | 死信监控 | `audit-service` 新增定时任务（参考 `AccountDeletionScanTask` 写法） | 每 5 分钟检查 `%DLQ%audit-v1` 堆积量，>0 打 ERROR 并写入 `AUDIT_TRANSPORT`；不自动重放，避免脏数据反复失败 |
| P0-1.6 | 审计文件与库的取舍写清 | `docs/services/audit/AUDIT_SERVICE_IMPL.md` §16 | 补充「MQ 不可用时仅本地文件留痕、库中缺行」的运行期语义，避免排障时误判为审计缺失 |

**验收**：触发一次 `USER_SESSION_REVOKE`，`audit_db.management_audit_log` 新增一行，审计文件不再出现 `audit-undelivered`，`audit-service` 控制台有对应 DEBUG/INFO。

### P0-2 身份与资金事件埋点

统一动作码（≤48 字符，入库后不可改名）：

| 动作码 | 目标类型 | 触发点 | 操作者 |
|---|---|---|---|
| `AUTH_LOGIN_SUCCESS` | `ACCOUNT` | `AuthServiceImpl.login` 成功分支 | 登录用户 |
| `AUTH_LOGIN_FAILURE` | `ACCOUNT` | `login` 密码错误、账号锁定、验证码失败分支 | 匿名 |
| `AUTH_LOGOUT` | `ACCOUNT` | `AuthServiceImpl.logout` | 当前用户 |
| `AUTH_PASSWORD_CHANGE` | `ACCOUNT` | `UserPasswordController` 改密成功 | 本人 |
| `USER_PAY_PASSWORD_SET` | `ACCOUNT` | `UserBalanceController` 设置支付密码 | 本人 |
| `USER_EMAIL_CHANGE` | `ACCOUNT` | `UserEmailController.changeOwnEmail` 成功 | 本人 |
| `PAYMENT_SUCCESS` | `PAYMENT` | `PaymentServiceImpl` 支付成功分支（`log.info("支付成功"` 处） | 支付单 userId |
| `PAYMENT_NOTIFY_REJECT` | `PAYMENT` | 验签失败、金额不符、超期通知三处 | 匿名 |
| `REFUND_EXECUTE` | `REFUND` | `PaymentRefundServiceImpl.refund` 入账成功 | 退款单 userId |

| 编号 | 改动 | 文件 | 具体做法 |
|---|---|---|---|
| P0-2.1 | 登录成功/失败 | `auth-service/.../service/impl/AuthServiceImpl.java` | 注入 `ManagementAuditLogger`，在各分支手动 `record`；`login` 成功时 actorUserId 取返回的 userId，失败时传 `null` |
| P0-2.2 | 登录失败不得存明文账号 | 同上 | `targetId` 存「首字符 + `***` + 域名」或 SHA-256 前 16 位，复用 `LoginAttemptServiceImpl` 的摘要口径；`clientIp`/`userAgent` 由 logger 自动采集 |
| P0-2.3 | 登出 | 同上 | `logout` 成功后记录 `AUTH_LOGOUT`；注意该方法当前无日志，顺带补一条 INFO |
| P0-2.4 | 改密/支付密码/换邮箱 | `user-service` 对应 Controller 或 Service | 三个接口都是本人操作，注解的 `roles` 过滤不适用，用 `ManagementAuditLogger` 手动记录；动作码见上表 |
| P0-2.5 | 支付成功 | `payment-service/.../service/impl/PaymentServiceImpl.java` | 在 `log.info("支付成功"...)` 前记录，actorUserId 用 `paymentDO.getUserId()`；**不要**用注解，回调无 SecurityContext |
| P0-2.6 | 支付通知拒绝 | 同上 | 验签失败、金额不一致、超期三处各记一条 FAILURE，`errorCode` 传具体原因码，便于按渠道排查伪造回调 |
| P0-2.7 | 退款执行 | `payment-service/.../service/impl/PaymentRefundServiceImpl.java` | 入账成功后记录 `REFUND_EXECUTE`，`after` 放 `{refundNo, amount}`；失败时记录 FAILURE 后抛出 |
| P0-2.8 | 敏感字段 | `common-web/.../audit/ManagementAuditLogger.java` | 上述动作的 `before/after` 禁止携带密码、验证码、完整邮箱；只放状态与金额 |

**验收**：连续 5 次错误密码登录 → 审计表 5 条 `AUTH_LOGIN_FAILURE` 且 `target_id` 非明文；余额支付成功 → 1 条 `PAYMENT_SUCCESS`；退款成功 → 1 条 `REFUND_EXECUTE`。

### P0-3 requestId 全链路

| 编号 | 改动 | 文件 | 具体做法 |
|---|---|---|---|
| P0-3.1 | 网关生成/透传 | 新增 `gateway-service/.../filter/RequestIdGlobalFilter.java` | 实现 `GlobalFilter, Ordered`，`getOrder()` 返回 `Ordered.HIGHEST_PRECEDENCE`；取 `X-Request-Id`，缺失则 `UUID` 去横线；写入 request header 与 response header。参考 `LoginRateLimitGlobalFilter` 的 `@Component` 写法 |
| P0-3.2 | 下游沿用 | 已有 `common-web/.../trace/RequestIdFilter.java` | 无需改动，网关透传后它会沿用；当前它生成的值与网关不同，是本条要修的问题 |
| P0-3.3 | Feign 传递 | 新增 `common-web/.../trace/RequestIdFeignInterceptor.java` | 实现 `RequestInterceptor`，从 `MDC.get("requestId")` 取值写入模板 header；MDC 为空时跳过（定时任务、异步线程） |
| P0-3.4 | 拦截器注册 | 新增 `common-web/.../trace/TraceFeignConfiguration.java` | `@Configuration(proxyBeanMethods = false)` 声明 `RequestInterceptor` bean；`common-web` 已被各服务扫描，不需逐服务配置。注意与现有 Bearer Token 拦截器并存，不要合并 |
| P0-3.5 | 日志格式 | `common-web/src/main/resources/audit-logback.xml` | 控制台与审计文件 pattern 改为 `%d ... [%thread] [%X{requestId:-}] %logger - %msg%n` |
| P0-3.6 | 网关日志格式 | `gateway-service/src/main/resources/logback-spring.xml` | 同步加 `[%X{requestId:-}]`；网关是 WebFlux，MDC 需在过滤器里 `contextWrite` 或直接 `MDC.put` 后 `doFinally` 清理 |
| P0-3.7 | 边缘入口 | `docker/nginx/default.conf.template` | 增加 `proxy_set_header X-Request-Id $request_id;`，让外部请求也有稳定标识（`$request_id` 为 nginx 内置变量） |
| P0-3.8 | 异步边界说明 | `docs/operations/tracing/SKYWALKING_TRACING.md` | 注明 `@Async`、RocketMQ 消费线程不继承 MDC，需要业务自行补传；不要宣称「全链路」已覆盖 |

**验收**：带 `X-Request-Id: test-123` 请求 `/api/orders/{id}/status`，响应头回显同值；order-service 业务日志、审计行、下游 user-service 日志三处 `requestId` 均为 `test-123`。

## 2. P1：管理埋点补齐与日志落盘

### P1-1 缺失的管理写操作

| 编号 | 接口 | 文件 | 注解 |
|---|---|---|---|
| P1-1.1 | 词库新增 | `user-service/.../NicknameBlacklistAdministrationController#add` | `@Audited(action="USER_BLACKLIST_ADD", targetType="NICKNAME_BLACKLIST")` |
| P1-1.2 | 词库启停 | 同上 `#setEnabled` | `@Audited(action="USER_BLACKLIST_TOGGLE", targetType="NICKNAME_BLACKLIST", targetId="#id")` |
| P1-1.3 | 词库删除 | 同上 `#delete` | `@Audited(action="USER_BLACKLIST_DELETE", targetType="NICKNAME_BLACKLIST", targetId="#id")` |
| P1-1.4 | 文件删除 | `file-service/.../FileController#delete` | `@Audited(action="FILE_DELETE", targetType="FILE", targetId="#fileKey", roles={"SYSTEM_ADMIN"})`；学生删自己的文件不入审计，避免刷表 |
| P1-1.5 | 账号注销提交 | `user-service/.../AccountDeletionServiceImpl#submit` | 事务提交后手动 `record`：`ACCOUNT_DELETION_SUBMIT`，`targetType=USER`，`after={effectiveAt}` |
| P1-1.6 | 账号注销撤回 | 同上 `cancel` | `ACCOUNT_DELETION_CANCEL`，与提交成对，便于判断冷静期内反复操作 |

**明确不做**（写进文档，避免后续重复讨论）：

- 审计日志查询接口 `AdminAuditLogController#logs` 不加审计：管理端每次翻页都记一条会把表刷满，且与 `@Audited` 注释中的口径冲突；导出功能上线时再单独记 `AUDIT_EXPORT`。
- 统计报表查询 `AdminSalesReportController` 不加审计：只读，无溯源价值。
- `FileBindingInternalController#ban` 不单独审计：调用方是头像/昵称处置，已在 `USER_AVATAR_RESET` / `USER_NICKNAME_RESET` 留痕，重复记录会掩盖真实操作者。

### P1-2 业务日志落盘与轮转

| 编号 | 改动 | 文件 | 具体做法 |
|---|---|---|---|
| P1-2.1 | 业务日志文件 appender | `common-web/src/main/resources/audit-logback.xml` | 新增 `SERVICE_FILE`（`logs/service/${APP_NAME}.log`，50MB 滚动、保留 30 天、总量 5GB），`root` 同时挂 `CONSOLE` 与 `SERVICE_FILE` |
| P1-2.2 | 网关同步 | `gateway-service/src/main/resources/logback-spring.xml` | 网关不依赖 common-web，需复制同一份 appender 与 root 配置 |
| P1-2.3 | 容器日志上限 | `docker-compose.yml` 的 `gateway` | 增加 `logging: driver: json-file, options: {max-size: "50m", max-file: "5"}`；其余服务未来容器化时按同一口径 |
| P1-2.4 | 审计异步队列兜底 | `audit-logback.xml` | 保持 `neverBlock=true`，但把 `queueSize` 从 2048 提到 8192；同时在 P0-1 完成后才成立「文件丢、库还在」的前提，文档需写明 |
| P1-2.5 | 忽略规则 | `.gitignore` | 已忽略 `logs/`，确认 `logs/service/` 同样被覆盖，不额外改 |

**验收**：本地启动 user-service，`logs/service/user-service.log` 有内容且按天滚动；`docker compose logs --tail=20 gateway` 正常，`docker inspect` 可见 `max-size`。

### P1-3 审计质量

| 编号 | 改动 | 文件 | 具体做法 |
|---|---|---|---|
| P1-3.1 | 注解补 before 能力 | `common-web/.../audit/Audited.java`、`AuditAspect.java` | 新增 `String before() default ""`，按 SpEL 求值后作为变更前状态；求值失败置空。只给 `ORDER_STATUS_ADVANCE`、`REFUND_DECISION`、`USER_STATUS_UPDATE` 三个动作使用，其余保持现状 |
| P1-3.2 | 字段级脱敏 | 新增 `common-web/.../audit/AuditMasker.java` | 序列化为 `JsonNode` 后递归按字段名脱敏（`password/passwd/secret/token/credential/payPassword/idCard/email/phone`），`AuditAspect.snapshot()` 与 `ManagementAuditLogger.record()` 的 before/after 都走它 |
| P1-3.3 | 脱敏范围说明 | `Audited.java` 注释 | 明确「注解路径按参数名 + 字段名双层脱敏，自定义对象也覆盖」，替换当前只按参数名的描述 |
| P1-3.4 | 审计服务日志配置对齐 | `audit-service/src/main/resources/logback-spring.xml` | 当前与网关同款、缺 `AUDIT_TRANSPORT` logger，补上与 `audit-logback.xml` 一致的配置，避免传输告警冒泡到 root |

## 3. P2：指标与治理

| 编号 | 改动 | 文件 | 具体做法 | 状态 |
|---|---|---|---|---|
| P2-1 | 投递指标 | `common-web/pom.xml`、`AuditPublisher.java`、14 个 `application.yml` | `micrometer-core` 以 provided 引入；`ObjectProvider<MeterRegistry>` 取不到时全部空操作。计数器为 `audit.publish.success/failure/rejected/unavailable`，另有 `audit.publish.queue.depth` 仪表。失败原因不入 tag（无限集合会撑爆时序基数），仍留在 `AUDIT_TRANSPORT` 日志 | 已完成 |
| P2-2 | 审计留存与归档 | `tools/archive-audit-logs.py`（新增） | 180 天为界：先导出 gzip CSV 并复核行数与 sha256，再按 5000 行分批删除；默认不删，需 `--apply`。归档账号必须独立于 `audit_writer`。对应 `PENDING_TASKS.md` C3 | 已完成 |
| P2-3 | 审计导出 | `audit-service`、管理端 | `GET /audit/admin/logs/export`，上限 5000 条超限 409；CSV 带 BOM 供 Excel 识别；导出前用 `AuditMasker.maskJson` 再脱敏一次，堵住「页面看不到但导出能看到」的绕过路径；`AUDIT_EXPORT` 留痕 | 已完成 |
| P2-4 | 异步链路验收 | `docs/operations/tracing/SKYWALKING_TRACING.md` | 按文档 §4 分三条路径验收：同步链路、异步边界、审计串联。异步边界当前结论是「未验收」，且审计关联不依赖 APM | 文档已完成，运行期未验收 |

### 写接口全覆盖：兜底切面规则

| 规则 | 说明 |
|---|---|
| 切入点 | `execution(* com.hbue.ordering..*Controller.*(..))`。项目无 `@RequestMapping(method=POST)` 写法，全为 `*Mapping` 快捷注解；若以后引入前者必须同步扩展识别，否则会形成新盲区 |
| 触发条件 | 方法带 `@PostMapping`/`@PutMapping`/`@PatchMapping`/`@DeleteMapping`，且**没有** `@Audited`、也没有 `@AuditCoverageExempt` |
| 动作码 | 类名去掉 `Controller` 与 `Administration/Internal/Management/Admin` 噪音词，方法名驼峰拆词，下划线连接转大写。例：`CartController#addItem` → `CART_ADD_ITEM`，`UserProfileController#update` → `USER_PROFILE_UPDATE`。超过 48 字符截断 |
| 目标类型 | 控制器名去 `Controller`，转下划线大写，最长 32 字符 |
| 目标 ID | 取参数名含 `id`/`uuid`/`key`/`no` 的标量参数，截断 64 字符；找不到留空，不把请求体当 ID |
| 快照 | 跳过 Servlet 请求/响应、会话、Principal、Jwt、MultipartFile；其余参数交给 `AuditMasker` 字段级脱敏，与 `@Audited` 同一口径 |
| 失败 | 业务异常取 `ErrorCode.code()`，其它取异常类名，与 `AuditAspect` 一致 |
| 不被覆盖 | GET/HEAD 等读接口；Feign 客户端上声明的 `*Mapping`（它们是调用方，服务端入口已被覆盖） |

**豁免清单**（12 个接口，Service 层已用更准确的前后状态记录）：

- `AuthController#login`、`#logout`
- `OrderController#advanceOrderStatus`
- `PaymentNotifyController#notify`、`PaymentRefundInternalController#refund`
- `UserRoleAdministrationController#assignRole`
- `UserScopeAdministrationController#replaceScopes`、`#revokeScope`
- `UserStatusAdministrationController#updateUserStatus`
- `UserSessionAdministrationController#revokeSessions`
- `UserModerationAdministrationController#resetAvatar`、`#resetNickname`

**验证**：用最小 Spring 上下文实跑——未标注方法产生 `DEMO_ADD_ITEM`，`@Audited` 方法只记一条，豁免方法不记，共 2 条，符合预期。

## 4. 统一动作码表（新增部分）

| 域 | 动作码 |
|---|---|
| 认证 | `AUTH_LOGIN_SUCCESS`、`AUTH_LOGIN_FAILURE`、`AUTH_LOGOUT`、`AUTH_PASSWORD_CHANGE` |
| 账号安全 | `USER_PAY_PASSWORD_SET`、`USER_EMAIL_CHANGE`、`ACCOUNT_DELETION_SUBMIT`、`ACCOUNT_DELETION_CANCEL`、`USER_SESSION_REVOKE_DEVICE`（单设备下线） |
| 内容治理 | `USER_BLACKLIST_ADD`、`USER_BLACKLIST_TOGGLE`、`USER_BLACKLIST_DELETE`、`CONTENT_REPORT_SUBMIT`、`CONTENT_REPORT_RESOLVE` |
| 文件 | `FILE_DELETE` |
| 资金 | `PAYMENT_SUCCESS`、`PAYMENT_NOTIFY_REJECT`、`REFUND_EXECUTE` |
| 审计自身 | `AUDIT_EXPORT`（管理端导出）、`AUDIT_ARCHIVE`（归档脚本写库留痕） |

命名规则沿用 `@Audited` 注释：领域_动作、全大写、入库后不改名。

## 5. 实施顺序

1. P0-1（送达 + 日志 + 死信监控）→ 否则后面新增的埋点同样只落本地文件。
2. P0-3（requestId 透传）→ 埋点上线后才有串联价值，且改动集中在 common-web 与网关，回归面小。
3. P0-2（身份与资金事件）→ 依赖 1 的送达能力。
4. P1-1（管理埋点补齐）→ 纯注解改动，可与 3 并行。
5. P1-2（日志落盘）、P1-3（before/脱敏）→ 收尾。
6. P2-1（指标）→ P2-3（导出）→ P2-2（归档）→ P2-4（异步验收文档）。指标放在归档前：归档会删数据，
   没有指标时无法判断「删之前链路是否正常」。

以上 1–5 与 P2 全部已实施，剩余工作是 §6 的运行期验收。

## 6. 运行期验收清单

| 项 | 步骤 | 预期 |
|---|---|---|
| 送达 | 改一次订单状态 | 库新增行；文件无 `audit-undelivered` |
| 幂等 | 重放同一 `eventId` | 库中仍只有一行，无异常 |
| 登录 | 5 次错密码 + 1 次成功 | 6 条审计，`target_id` 非明文 |
| 资金 | 余额支付 + 退款 | `PAYMENT_SUCCESS`、`REFUND_EXECUTE` 各一条 |
| 串联 | 带自定义 `X-Request-Id` 请求 | 网关、业务、下游日志同值 |
| 权限 | 学生调管理接口 | 1 条 FAILURE，`error_code` 与响应体一致 |
| 脱敏 | 触发带密码字段的动作 | 审计 JSON 中密码为 `***` |
| 分页 | 审计查询 `size=5` | `records` 5 条、`total` 正确 |
| 落盘 | 重启服务 | `logs/service/<app>.log` 仍保留历史 |
| 指标 | `curl :<服务端口>/actuator/metrics/audit.publish.success` | 返回计数器且 `value` 随操作增长；Broker 停掉后 `audit.publish.failure` 增长 |
| 队列 | 停 Broker 后连续触发 3000 次审计 | `audit.publish.queue.depth` 上升，`rejected` 增长，业务接口响应时间不受影响 |
| 导出 | 系统管理员在「系统日志」页点导出 | 下载 `audit-yyyyMMdd-HHmmss.csv`，Excel 打开中文不乱码；库里新增一条 `AUDIT_EXPORT` |
| 导出上限 | 构造超过 5000 条命中条件后导出 | 返回 409，页面提示「导出上限 5000 条」，而不是空文件 |
| 归档 | `python tools/archive-audit-logs.py --days 180` | 只导出不删除，打印待归档行数与 sha256 |
| 归档删除 | 同上加 `--apply --yes` | 过期行分批删除、近期行保留，并新增一条 `AUDIT_ARCHIVE` 记录导出文件名与哈希 |
| 兜底覆盖 | 调一次「支付密码找回确认」 | `audit_db` 新增 `PAY_PASSWORD_RECOVERY_CONFIRM`；同一操作不出现第二条重复记录 |
| 豁免不重复 | 登录一次 | 只有 `AUTH_LOGIN_SUCCESS` 一条，不额外出现 `AUTH_LOGIN` 兜底记录 |
| 会话治理 | 账号页查看会话后下线一台设备 | 查询不产生审计；下线产生一条 `USER_SESSION_REVOKE_DEVICE`，`target_id` 为目标 userUuid；全量下线仍只有 `USER_SESSION_REVOKE` 一条 |
| 举报受理 | 学生提交举报 / 管理员更新状态 | 提交产生 `CONTENT_REPORT_SUBMIT`，`target_id` 为对象公开标识且快照脱敏后入库；状态更新产生 `CONTENT_REPORT_RESOLVE`，`before/after` 记录状态变化 |

## 7. 风险与边界

- 审计事件量会随登录、支付埋点上升，`audit-events-v1` 需评估分区与保留策略；登录失败是高频事件，必要时按 IP 聚合后再入库。
- **兜底切面把覆盖面扩到全部写接口后，事件量会显著增加**：购物车增删、收藏、通知已读、聊天等高频自助操作现在都会产生审计行。
  2048 容量队列在持续高压下可能满，届时 `audit.publish.rejected` 增长、入库路径丢事件（本地文件仍有）。
  若压测确认撑不住，优先在切面里按动作码白名单降级采样，而不是关掉切面——关掉就又回到有盲区的状态。
- 投递已改为异步（单线程 + 2048 有界队列），Broker 抖动不会再拖慢登录/下单；代价是队列满时会丢「入库」路径。队列深度与 `rejected` 计数就是给这种情况准备的观测点。
- `ManagementAuditLogger` 在非 Web 线程取不到 IP/UA，定时任务产生的审计这两列为空，属预期行为。
- 归档脚本需要高权账号，这是有意为之：它与 `audit_writer` 的权限边界必须分开。若把 DELETE 权限加回服务账号，整套「写审计的账号不能删审计」的设计就失效了。
- 本期不做集中式日志平台（ELK/Loki），业务日志仍以本地文件 + 控制台为准；跨服务检索依赖 `requestId` 手工过滤。
