# Spring Boot 4.2 升级记录与方案

> 状态：**已执行，当前基线为 Spring Boot 4.2.0**（2026-12-16 完成全量依赖与代码迁移，主干已切换）。
> 版本组合为 **Boot 4.2.0 + Spring Cloud 2026.0.0 + SCA 2025.1.0.0 + Spring AI 2.1.0 +
> Spring AI Alibaba 2.1.0.1 + Seata 2.7.0**。旧版 4.1.3 / 4.0.x 方案的对比结论保留在
> [`FRAMEWORK_COMPAT_PROBE.md`](FRAMEWORK_COMPAT_PROBE.md) §2.8 与本文 §3。

## 1. 目标与范围

### 1.1 为什么升

接入 Spring AI 2.x。Spring AI 的版本线约束是硬性的：

| Spring AI | 支持的 Spring Boot |
|---|---|
| 1.0.x / 1.1.x | 3.4.x / 3.5.x |
| 2.0.x | 4.0.x / 4.1.x |
| 2.1.x | 4.2 |

项目要求使用 Spring AI 2.x，且 2026-12 时最新 GA 为 Boot 4.2.0 线（SAA 2.1.0.1、Spring AI 2.1.0
均以 Boot 4.2.0 为编译基线），因此最终按最新版本迁移。

### 1.2 范围

- 全部 27 个 Java 模块从 Boot 3.5.16 升到 Boot 4.2.0。
- `common-web` 内置 Seata 2.7.0 的 Boot 4.2 兼容桥（详见 §5.1）。
- 业务功能、数据库结构、接口契约不变（网关路由配置前缀随 Gateway 5.x 调整，见 §5.3）。

### 1.3 非目标

- 不在本次迁移中新增 `ai-service`；Spring AI / SAA 只进入根 pom 的 BOM 管理与兼容探针。
- 不修复历史遗留的存量测试失修（见 §5.5），不改变其业务预期。

## 2. 当前版本矩阵（已落地）

| 组件 | 升级前 | 当前 | 说明 |
|---|---|---|---|
| Java | 25 | 25 | 不变（Boot 4 要求 Java 17+） |
| Spring Boot | 3.5.16 | **4.2.0** | Spring Framework 7.1.0 / Security 7.2.0 / Jackson 3.1.8 |
| Spring Cloud | 2025.0.0 | **2026.0.0** | BOM 声明 `spring-boot.version=4.2.0` |
| Spring Cloud Alibaba | 2025.0.0.0 | **2025.1.0.0** | Nacos client 3.1.1、Sentinel 1.8.9、RocketMQ 5.3.1；当前无 2026 版本 |
| Spring AI | — | **2.1.0** | 仅根 pom BOM 引入 |
| Spring AI Alibaba | — | **2.1.0.1** | 仅根 pom BOM 引入 |
| Seata | SCA 托管 2.x | **2.7.0** | 根 pom 在 SCA BOM 之前覆盖 `seata-spring-boot-starter` 版本 |
| MyBatis-Plus | 3.5.8（Boot 3 starter） | **3.5.19** | `mybatis-plus-spring-boot4-starter`，分页拦截器拆到 `mybatis-plus-jsqlparser` |
| Redisson | 3.x starter | **4.9.0** | 自带 `redisson-spring-data-42`，不再手工排除/补引 spring-data 模块 |
| Druid | 1.2.x（Boot 3 starter） | **1.2.28** | `druid-spring-boot-4-starter` |
| springdoc | 2.9.x | **3.3.0** | 父 pom 基于 Boot 4.2.0 |
| Lombok / Mockito | 根 pom 手工覆盖 | 由 Boot 4.2 BOM 管理 | 删除 `lombok.version`、`mockito.version` 覆盖 |

**越界说明**：SCA 2025.1.0.0 编译基线为 Boot 4.0.0，无 2026 / 4.2 对应版本；在 4.2.0 上
Nacos 注册、配置拉取、Sentinel、Seata 均已实测可用，但 Seata 需 §5.1 的兼容桥。
其余组件均为官方声明或上游自带适配。

## 3. 落点决策（保留历史对比）

| 候选 | Spring AI 2 | SAA | SCA 官方支持 | Boot 支持窗口 | 结论 |
|---|---|---|---|---|---|
| Boot 3.5.16 | ❌ 仅 1.1.x | ✅ 1.1.2.2 | ✅ 2025.0.0.0 | 已 EOL | 不满足「必须用 2.x」 |
| Boot 4.1.3 | ✅ 2.0.3 GA | ✅ 2.0.3.0 GA | ⚠️ 声明 4.0，需实测 | 2027-07-31 | 可行但非最新 SAA；Cloud 2025.1 兼容校验器不认 4.1 |
| Boot 4.0.10 | ✅ 2.0.3 GA | ❌ 仅 milestone | ✅ 2025.1.0.0 | 2026-12-31 结束 | 官方配套且无需 Seata 桥，但非最新 SAA |
| **Boot 4.2.0** | ✅ **2.1.0** | ✅ **2.1.0.1** | ⚠️ 2025.1.0.0 + Seata 桥 | 2027-12-31 | **最终采用**：版本最新，桥已生产化 |

4.2.0 的唯一障碍是 Seata 2.7.0 仍以旧包名 `org.springframework.boot.env.EnvironmentPostProcessor`
注册环境后处理器，Boot 4.2 迁移包名后映射表 `StarterConstants.PROPERTY_BEAN_MAP` 为空导致启动失败。
该问题已由 `common-web` 内约 200 行的兼容桥解决，且桥在映射表非空时自动跳过，待 Seata 上游修复后
可不改配置退场。

## 4. 迁移清单与结果

| 优先级 | 项目 | 结果 | 处理摘要 |
|---|---|---|---|
| P0 | Seata @ Boot 4.2 | ✅ 已解决 | `common-web` 新增 `SeataBoot42EnvironmentPostProcessorBridge`，以 `org.springframework.boot.EnvironmentPostProcessor` 新键注册，扫描 Seata 配置属性类填充映射表；order / stock / coupon 启动均注册 TM/RM 2.7.0 并完成 AT 数据源代理 |
| P0 | Nacos client @ Boot 4.2 | ✅ 已实测 | 网关、订单、购物车、支付、库存、优惠券、评价、审计、统计均启动并注册 Nacos；网关从 Nacos 拉取 `gateway-service.yaml` 且路由命中下游 |
| P1 | Jackson 2 → 3 | ✅ 已完成 | 全部导入迁至 `tools.jackson.databind/core`；`JsonProcessingException` → `JacksonException`（改为非受检异常，清理 multi-catch 与 catch 顺序）；`ObjectMapper.findAndRegisterModules` → `JsonMapper.builder().findAndAddModules()`；`fieldNames()` → `propertyNames()`；`@Json*` 注解保持 `com.fasterxml.jackson.annotation` |
| P1 | Spring Security 7 | ✅ 已完成 | `@WebMvcTest` 迁至 `org.springframework.boot.webmvc.test.autoconfigure` 并引入 `spring-boot-starter-webmvc-test`；`cart-service` 的 `CartSecurityConfig` 补 `@EnableWebSecurity`（Boot 4.2 切片不再隐式注册 `HttpSecurity`） |
| P2 | 测试框架 / 切片 | ✅ 已完成 | `HttpMessageConvertersAutoConfiguration` 迁至 `org.springframework.boot.http.converter.autoconfigure`；`MongoClientSettingsBuilderCustomizer` 迁至 `org.springframework.boot.mongodb.autoconfigure`；测试构造器与 Mockito 适配已补齐 |
| P2 | starter 坐标重命名 | ✅ 已完成 | `spring-boot-starter-web` → `spring-boot-starter-webmvc`；`aop` → `aspectj`；网关换 `spring-cloud-starter-gateway-server-webflux` |
| P2 | springdoc 3.3.0 | ✅ 已完成 | 依赖升级；order / comment / audit 启动后 `/v3/api-docs` 可用 |
| P3 | MyBatis-Plus 3.5.19 | ✅ 已完成 | 换 Boot 4 starter；`IService` / `ServiceImpl` 迁至 `com.baomidou.mybatisplus.spring.service`；`audit-service` 显式补 `mybatis-plus-jsqlparser` |
| P3 | Redisson 4.9.0 | ✅ 已完成 | 移除旧 `redisson-spring-data-35` 与排除配置，使用 starter 自带的 `redisson-spring-data-42` |
| P3 | Druid 1.2.28 | ✅ 已完成 | 13 个模块换 `druid-spring-boot-4-starter` |
| P3 | SkyWalking agent | 未验证 | 本次未接入/验证 |
| P3 | 健康探针 | ✅ 正常 | `/actuator/health` 返回 `UP`；`/livez`、`/readyz` 未与业务路径冲突 |

## 5. 本次执行记录（2026-12-16）

### 5.1 Seata 兼容桥（`common-web`）

- 位置：`common-web/src/main/java/com/hbue/ordering/common/web/seata/SeataBoot42EnvironmentPostProcessorBridge.java`，
  通过 `common-web/src/main/resources/META-INF/spring.factories` 以新键
  `org.springframework.boot.EnvironmentPostProcessor` 注册，`Ordered.HIGHEST_PRECEDENCE` 执行。
- 逻辑：反射读取 `StarterConstants.PROPERTY_BEAN_MAP`；类不存在（未引入 Seata 的服务）直接返回；
  映射表已非空则跳过（兼容 Seata 未来自身修复）；为空时扫描
  `org.apache.seata.spring.boot.autoconfigure.properties` 下带 `@ConfigurationProperties` 的类，
  登记前缀及 kebab→camel 别名，并补充包外条目 `seata.tcc.fence`、`seata.saga.state-machine`；
  扫描结果为空时抛 `IllegalStateException` 阻止静默启动失败。
- 验证：order-service、stock-service、coupon-service 启动日志均出现
  `register TM success ... client version:2.7.0`、`register RM success`、
  `Auto proxy data source 'dataSource' by 'AT' mode`。

### 5.2 网关 Gateway 5.1 适配

- 配置前缀：`GatewayProperties` 前缀由 `spring.cloud.gateway` 改为 `spring.cloud.gateway.server.webflux`；
  `docs/nacos/gateway-service.yaml` 已使用新前缀，无需改动，实测路由加载并转发（下游未启动时返回 503）。
- 启动冲突：`GatewayAutoConfiguration.requestRateLimiterGatewayFilterFactory` 直接注入单个
  `RateLimiter`，而本服务定义了三个 `RedisRateLimiter`（登录 / 普通写 / 互动写）。
  由于路由未使用内置 `RequestRateLimiter` 过滤器，在 `gateway-service/src/main/resources/application.yml`
  显式配置 `spring.cloud.gateway.server.webflux.filter.request-rate-limiter.enabled: false`，
  三个自定义全局过滤器继续通过 `@Qualifier` 精确注入，启动与 401 响应均正常。

### 5.3 兼容桥之外的代码迁移面

- 82+ 个文件完成 Jackson 3 包名与类型迁移；`AuditMasker` 改用 `propertyNames()` 并合并 multi-catch；
  `SalesRankingCacheServiceImpl` 调整 `JacksonException` 与 `RuntimeException` 的 catch 顺序；
  `DefaultDataScopeService`、`ReviewAuthorityServiceImpl` 移除已无意义的 `IOException` 分支。
- `CommentMongoConfig` 自定义器包名更新。
- `CartReorderServiceImpl` 补回缺失的 `unavailable(...)` 私有方法（历史遗漏，编译期暴露）。
- `StatisticsServiceApplication` 显式导入 `UserScopeInternalClientFallbackFactory`、
  `WindowInternalClientFallbackFactory`，修复受限组件扫描导致的 Feign 客户端启动失败。
- `RecommendationServiceApplication` 显式导入 `StockServiceClientFallbackFactory`，修复同类问题。
- 测试适配：`@WebMvcTest` 新包与 `spring-boot-starter-webmvc-test`、`JsonMapper` 构建方式、
  `FileBlacklistServiceTest` / `OrderTimeoutServiceTest` / `UserServiceImpl*` 构造器补 mock、
  `CartAuthorizationTest` 补 `CartReorderService` mock。

### 5.4 构建与运行验证

- `mvn -B -DskipTests install`：27 个模块全部 `BUILD SUCCESS`。
- `mvn -B -fn test`：24 个模块 `SUCCESS`；`order-service`、`user-service`、`auth-service`
  存在存量测试失修（见 §5.5），与 Boot 4.2 迁移无关。
- **失修测试已于当日修复**（见 §5.5 修复记录）：`mvn -B test` 全部 27 个模块
  `BUILD SUCCESS`，0 失败 0 错误。
- 启动实测（`spring-boot:run`，本地 Nacos/Redis/MySQL/Seata TC/Mongo 基础设施）：

| 服务 | 端口 | 结果 |
|---|---|---|
| gateway-service | 9090 | 启动成功，Nacos 注册，健康检查 200，安全链 401 JSON 正常，路由转发到下游返回 503（下游未启动，路由已命中） |
| order-service | 9091 | 启动成功，Seata TM/RM 2.7.0 注册，AT 代理生效，`/actuator/health` UP，`/v3/api-docs` 200 |
| user-service | 9092 | 启动成功，Nacos 注册，健康 UP |
| auth-service | 9094 | 启动成功，Nacos 注册，健康 UP |
| product-service | 9093 | 启动成功，Nacos 注册，健康 UP |
| cart-service | 9103 | 启动成功，Nacos 注册，健康 UP，`/cart/ping` 未登录返回 401 |
| payment-service | 9101 | 启动成功，Nacos 注册，健康 UP |
| file-service | 9102 | 启动成功，Nacos 注册，健康 UP |
| stock-service | 9104 | 启动成功，Seata TM/RM 注册，AT 代理生效，健康 UP |
| coupon-service | 9113 | 启动成功，Seata TM/RM 注册，AT 代理生效，健康 UP |
| comment-service | 9105 | 启动成功，Nacos 注册；健康 DOWN 是因为本地 MongoDB 要求认证而当前环境账号未授权（`Unauthorized: Command listDatabases requires authentication`），与迁移无关 |
| audit-service | 9115 | 启动成功，Nacos 注册，健康 UP |
| statistics-service | 9111 | 启动成功，Nacos 注册，健康 UP（修复见下） |
| notification-service | 9107 | 启动成功，Nacos 注册，健康 UP |
| support-service | 9114 | 启动成功，Nacos 注册，健康 UP |
| recommendation-service | 9112 | 启动成功，Nacos 注册，健康 UP（修复见下） |
| search-service | 9106 | **启动失败（基础设施版本不匹配）**：Boot 4.2 带入 Elasticsearch Java Client 9.5.6 / Spring Data Elasticsearch 6.2.0，请求头带 `compatible-with=9`；本地与 `docker-compose.yml` 仍是 Elasticsearch 8.19.4，服务端返回 `400 Accept version must be either version 8 or 7, but found 9`（见 §6） |

> 统计服务与推荐服务首次启动各暴露一处同类存量缺陷：两服务只扫描自身业务包与 `common` 包，
> 但启用的 Feign 客户端声明了 `fallbackFactory`，其 `@Component` 降级工厂位于 `user-api` /
> `product-api` / `stock-api` 包下，不在组件扫描范围内，Sentinel Feign 创建客户端时因找不到
> `FallbackFactory` Bean 而启动失败。已分别在 `StatisticsServiceApplication`、`RecommendationServiceApplication`
> 显式 `@Import` 对应降级工厂后通过验证；该缺陷在旧基线同样存在，不属于 Boot 4.2 回归。

### 5.5 存量测试失修（与本次迁移无关）

以下测试在迁移前即与实现不一致（依据 `git log` 时间与签名对比），本次未修改其业务预期：

- `order-service` `OrderAdminContractTest`（2 条）：反射查找的 `OrderController.salesReport(Jwt, Long, LocalDateTime, LocalDateTime)`
  已迁移至 `statistics-service` 的 `AdminSalesReportController`，测试未同步。
- `order-service` `OrderPersistenceServiceTest`、`OrderServiceImplTest`（各 1 条）：测试夹具中的订单未设置
  `status`，`RefundRules.refundableUntil` 在 `Set.contains(null)` 处抛 NPE（实现 2026-12-11 变更，测试 2026-12-01）。
- `user-service` `UserDirectoryAdministrationControllerContractTest`（2 条）：`directory(...)` 新增了
  `userUuid` 参数（6 参 → 7 参），测试仍按旧签名查找。
- `auth-service` `AuthServiceImplTest`（2 条）：`RefreshTokenService.createRefreshToken` 由 5 参改为
  7 参（新增 `sessionId`、`DeviceInfo`），测试 mock 仍按旧签名打桩，导致返回 null。

> 以上 4 个模块的失败均可在旧基线复现，不属于框架升级回归；另网关 `RateLimiter` 冲突与
> `CartAuthorizationTest` 切片失败已在本次迁移中修复。

### 5.5.1 失修测试修复记录（2026-12-16 当日）

8 条失修测试全部修复后全量 `mvn -B test` 27 模块 `BUILD SUCCESS`：

- `OrderAdminContractTest` 2 条报表契约测试**随接口搬家**至 statistics-service 新建
  `AdminSalesReportContractTest`，并按新契约更新（7 参签名、新增 restaurantId/bucket/compare、
  from/to 改必填）；order 侧仅保留队列契约测试。statistics-service 此前无测试依赖，
  pom 补 `spring-boot-starter-test`（test scope）。
- `OrderPersistenceServiceTest.sharedOrderResponsesNeverExposePickupCode` 与
  `OrderServiceImplTest.shouldReturnWinnerOrderAfterConcurrentUniqueKeyConflict`：夹具订单
  未设 `status`，`RefundRules` 的 `Set.of(...).contains(null)` 抛 NPE；夹具分别补
  「待取货」「待支付」初始状态（新建订单的真实初始态）。
- `UserDirectoryAdministrationControllerContractTest` 2 条：反射查找同步 7 参签名
  （新增 `userUuid` 参数，位于第 2 位），参数索引与 required 断言全部顺延更新。
- `AuthServiceImplTest` 2 条：`createRefreshToken` 打桩从未升级到刷新链路实际调用的
  7 参重载（凭据版本 + 会话首签时间 + 会话 ID + 设备信息），mock 返回 null 导致轮换失败；
  两处打桩与一处 `never()` 校验均改按 7 参重载。

## 6. 未验证项 / 后续事项

- **Elasticsearch 服务端升级（search-service 启动阻塞）**：✅ 已完成（2026-12-16）。
  `docker-compose.yml` 镜像升至 `elasticsearch:9.5.7`（与 Boot 4.2 的 Java Client 9.5.6 同 minor），
  架构 / README / 服务 / AI 集成文档同步。升级方式：容器与 8.x 数据卷直接重建（旧索引仅 75 条
  可重建文档，升级前已导出备份 `backup/es-menu-products-v1-export-20261216.json`），
  search-service 启动后经 `/internal/search/rebuild` 全量重建 75 条并原子切换别名。
  验证结论：`/actuator/health` UP、集群 green、`compatible-with=9` 请求头被服务端接受；
  服务层原样 DSL 实测——主搜索 bool_prefix 多字段（"瓶装"→1、"家常"经窗口名→11）、
  菜名联想单字前缀（"瓶"→1）、term 过滤（restaurantId=1→11）全部正常。
- **Seata 真实全局事务**：✅ 已完成 L2 验收（2026-12-16，工具脚本 `tools/seata-l2-verify.py`
  可复用）。真实登录（CUSTOMER 账号 + Redis 直读验证码答案）后走 order-service 完整链路：
  - 提交样：下单 1 份在售菜品，HTTP 200，`orders`/`order_items` 落库、stock_db 库存扣减 1，
    二阶段提交后 order_db 与 stock_db 的 `undo_log` 均清空；
  - 回滚样：下单数量 999999 超过库存，stock-service 返回 `STOCK_409_01`（HTTP 409），
    全局回滚后无新增订单行、库存不变、`undo_log` 清空；
  - 结论：Boot 4.2.0 + Seata 2.7.0（含 §5.1 兼容桥）跨库 AT 模式提交/回滚全部通过，9/9 断言 PASS。
- **DashScope 真实 Key**：`AI_DASHSCOPE_API_KEY` 未配置，Spring AI 2.1.0 / SAA 2.1.0.1 仅通过
  Ollama 实测（chat / embedding / structured output）。
- **备选验证项**：其余 16 个应用服务已逐一启动并注册 Nacos（仅 search-service 受 ES 版本阻塞，
  comment-service 健康检查受本地 Mongo 认证配置影响）。
- **存量消息兼容**：Jackson 3 迁移后 Redis / RocketMQ 中历史消息的读取未做端到端回放验证。
- **SkyWalking agent**：未验证对 Spring 7 / Tomcat 11 的字节码增强。
- 本地 MongoDB 认证环境问题需在联调环境补齐（`comment_db` 用户权限）。
- 上游反馈：可向 Seata 提 issue 说明 Boot 4.2 的 `EnvironmentPostProcessor` 注册键变更与最小适配方案。

## 7. 回滚策略

- 迁移在主干工作区完成，回滚以提交为单位反向 revert 或切回升级前 commit。
- 若需回退基线：Seata 兼容桥可保留到 Boot 4.1/4.0 环境（映射表非空时自动跳过），其余 Jackson 3、
  Security 7 等改造需按模块整体回退，不可与 Boot 3.5 混用。
- 网关 `request-rate-limiter` 禁用配置仅在 `GatewayAutoConfiguration` 仍要求单一 `RateLimiter`
  时需要；升级到修复该注入方式的版本后可移除。

## 8. 关联文档

- [`docs/operations/upgrade/FRAMEWORK_COMPAT_PROBE.md`](FRAMEWORK_COMPAT_PROBE.md)：三套版本组合探针实测与 Seata 桥验证
- [`tools/compat-probe/README.md`](../../../tools/compat-probe/README.md)：探针工程说明与端点
- [`docs/features/ai/SPRING_AI_INTEGRATION.md`](../../features/ai/SPRING_AI_INTEGRATION.md)：Spring AI 接入设计、模型切换架构、业务场景
- [`docs/architecture/system/ARCHITECTURE.md`](../../architecture/system/ARCHITECTURE.md)：升级完成后需同步更新技术选型表
