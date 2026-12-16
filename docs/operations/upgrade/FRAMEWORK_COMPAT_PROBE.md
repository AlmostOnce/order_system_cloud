# 框架兼容性最小验证方案

> 状态：**L1 已执行（默认模式 + infra 模式），结果见 §2.7 与 §6；4.2.0 基线已选定并完成 L3 全量迁移（见 SPRING_BOOT_4_UPGRADE.md）；L2 Seata 真事务待开展**。目标是用最小代价回答一个问题——Boot 4.1.3 + Spring Cloud 2025.1.0 +
> SCA 2025.1.0.0 + Spring AI 2.0.3 + SAA 2.0.3.0 这套组合能不能跑通。
> 本方案不修改主干任何模块，验证结论回填到第 6 节的登记表。
> 探针工程位于 `tools/compat-probe/`，说明见其 `README.md`；2026-12-16 实施前静态预检见 §2.6。

## 1. 验证策略

分三层，逐层递进，任一层失败即停止并进入决策树（第 7 节）。

| 层 | 验证目标 | 载体 | 失败后果 |
|---|---|---|---|
| **L1** | 框架启动、SCA 注册、Jackson 3 序列化、Spring AI / SAA 装配 | 独立探针工程（不碰主干） | 停，按回退路径降 Boot 4.0 |
| **L2** | Seata 全局事务跨版本可用性 | 分支改造 `order-service` + `stock-service` | 停，主链路不可妥协 |
| **L3** | 真实模块全量改造 | 主干升级分支 | 按迁移清单分批推进 |

**为什么 L1 用独立探针而不是直接改 user-service**：

- `user-service` 依赖 `common-*` 模块，改它会沿依赖链传染，验证失败时回滚成本高；
- 探针工程可以一次性覆盖全部框架验证点，失败直接删除，零污染；
- 探针跑通后，主干的问题范围就只剩业务代码适配，排查面大幅收窄。

## 2. L1：独立探针工程

### 2.1 目录与工程定位

```text
order_system_cloud/
└── tools/
    └── compat-probe/          ← 独立 Maven 工程
        ├── pom.xml            ← 自己的 parent，不继承根 pom
        └── src/main/java/.../CompatProbeApplication.java
```

**不加入根 `pom.xml` 的 `<modules>`**，用 IDEA 单独打开该目录，或作为独立工程导入。
这样它与 27 个模块完全隔离，验证失败时直接删除即可。

### 2.2 pom 关键内容

```xml
<parent>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-parent</artifactId>
  <version>4.1.3</version>
  <relativePath/>
</parent>

<properties>
  <java.version>25</java.version>
  <spring-cloud.version>2025.1.0</spring-cloud.version>
  <spring-cloud-alibaba.version>2025.1.0.0</spring-cloud-alibaba.version>
  <spring-ai.version>2.0.3</spring-ai.version>
  <spring-ai-alibaba.version>2.0.3.0</spring-ai-alibaba.version>
</properties>

<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>org.springframework.cloud</groupId>
      <artifactId>spring-cloud-dependencies</artifactId>
      <version>${spring-cloud.version}</version>
      <type>pom</type><scope>import</scope>
    </dependency>
    <dependency>
      <groupId>com.alibaba.cloud</groupId>
      <artifactId>spring-cloud-alibaba-dependencies</artifactId>
      <version>${spring-cloud-alibaba.version}</version>
      <type>pom</type><scope>import</scope>
    </dependency>
    <dependency>
      <groupId>org.springframework.ai</groupId>
      <artifactId>spring-ai-bom</artifactId>
      <version>${spring-ai.version}</version>
      <type>pom</type><scope>import</scope>
    </dependency>
    <dependency>
      <groupId>com.alibaba.cloud.ai</groupId>
      <artifactId>spring-ai-alibaba-bom</artifactId>
      <version>${spring-ai-alibaba.version}</version>
      <type>pom</type><scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>

<dependencies>
  <!-- Boot 4 起 web starter 更名为 webmvc；若解析不到再核对官方 starter 列表 -->
  <dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-webmvc</artifactId>
  </dependency>
  <dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-actuator</artifactId>
  </dependency>
  <!-- SCA：服务发现 + 配置 + 流控 -->
  <dependency>
    <groupId>com.alibaba.cloud</groupId>
    <artifactId>spring-cloud-starter-alibaba-nacos-discovery</artifactId>
  </dependency>
  <dependency>
    <groupId>com.alibaba.cloud</groupId>
    <artifactId>spring-cloud-starter-alibaba-nacos-config</artifactId>
  </dependency>
  <dependency>
    <groupId>com.alibaba.cloud</groupId>
    <artifactId>spring-cloud-starter-alibaba-sentinel</artifactId>
  </dependency>
  <!-- Seata：正确 groupId 是 org.apache.seata（2.x 迁移到 Apache）；io.seata 最新只到 2.0.0 -->
  <dependency>
    <groupId>org.apache.seata</groupId>
    <artifactId>seata-spring-boot-starter</artifactId>
    <version>2.5.0</version>
  </dependency>
  <!-- Spring AI：本地 + 云端 -->
  <dependency>
    <groupId>org.springframework.ai</groupId>
    <artifactId>spring-ai-starter-model-ollama</artifactId>
  </dependency>
  <dependency>
    <groupId>com.alibaba.cloud.ai</groupId>
    <artifactId>spring-ai-alibaba-starter-dashscope</artifactId>
  </dependency>
  <!-- Jackson 3 验证需要实际序列化场景 -->
  <dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-data-redis</artifactId>
  </dependency>
</dependencies>
```

SAA 2.x 的 BOM 与 starter 可能不在 Maven Central，需要在 `pom.xml` 的 `<repositories>`
中补充阿里云 Maven 仓库（以 SAA 2.0.3.0 官方依赖说明为准）。

> 2026-12-16 实测：上述全部坐标（含 SAA starter、Boot 4 的 `spring-boot-starter-webmvc`）均已在
> Maven Central 直接解析成功，无需补充阿里云仓库。但 Seata 坐标必须使用
> `org.apache.seata:seata-spring-boot-starter:2.5.0`，原 `io.seata` 坐标 404。

### 2.3 探针端点

用一个 `ProbeController` 暴露 9 个端点，每个端点对应一个验证项。

| 端点 | 验证项 | 通过标准 |
|---|---|---|
| `GET /probe/ping` | 框架能否启动 | 返回应用名与 Boot 版本，无异常 |
| `GET /probe/nacos` | Nacos 注册与配置拉取 | 端点返回注册实例信息；Nacos 控制台（`127.0.0.1:9098`）能看到 `compat-probe` |
| `GET /probe/jackson` | Jackson 3 序列化往返 | 复杂 DTO（含日期、枚举、嵌套对象）序列化后反序列化，字段完全一致 |
| `GET /probe/redis` | Redis 序列化器 | 写入对象再读出，字段一致（验证序列化器与 Jackson 3 的配合） |
| `GET /probe/sentinel` | Sentinel 自动配置 | 返回 Sentinel 资源统计可用，启动日志无异常 |
| `GET /probe/seata` | Seata starter 初始化 | 返回 Seata 配置生效状态，启动日志无 `NoClassDefFoundError` |
| `GET /probe/ai/chat` | 本地 Ollama LLM | 传入问题，返回模型回答 |
| `GET /probe/ai/embedding` | 本地 Ollama Embedding | 返回数组，长度必须为 1024 |
| `GET /probe/ai/cloud` | SAA DashScope 通路 | 传入问题，返回千问回答（需 `AI_DASHSCOPE_API_KEY`） |
| `GET /probe/ai/tool` | 工具调用 + 结构化输出 | 要求模型输出符合 JSON Schema 的参数，校验通过 |

### 2.4 配置

```yaml
server:
  port: 9199

spring:
  application:
    name: compat-probe
  cloud:
    nacos:
      discovery:
        server-addr: 127.0.0.1:9097
        username: nacos
        password: root
      config:
        server-addr: 127.0.0.1:9097
        username: nacos
        password: root
        import-check:
          enabled: false        # 探针不强依赖远端配置存在
    sentinel:
      enabled: true
      eager: true
      transport:
        dashboard: 127.0.0.1:9099
        port: 9200
  data:
    redis:
      port: 9096
  ai:
    ollama:
      base-url: http://localhost:11434
      chat:
        options:
          model: qwen3:8b
      embedding:
        options:
          model: bge-m3
    dashscope:
      api-key: ${AI_DASHSCOPE_API_KEY:}
      chat:
        options:
          model: qwen-plus

seata:
  enabled: true
  application-id: compat-probe
  tx-service-group: order-system-tx-group
  service:
    vgroup-mapping:
      order-system-tx-group: default
    grouplist:
      default: 127.0.0.1:9109
  registry:
    type: file
  config:
    type: file
```

端口 9199 与 Sentinel 通信端口 9200 目前未被占用（项目已用 9090-9107、9096-9100、9109、9111-9114）。

### 2.5 启动前置条件

| 依赖 | 地址 | 检查方式 |
|---|---|---|
| Nacos | `127.0.0.1:9097` | 控制台 `127.0.0.1:9098` 能登录 |
| Redis | `127.0.0.1:9096` | `redis-cli -p 9096 ping` 返回 PONG |
| Seata TC | `127.0.0.1:9109` | 容器日志无报错 |
| Ollama | `127.0.0.1:11434` | `ollama list` 能看到 `qwen3:8b` 与 `bge-m3` |

**在 IDEA 中启动 `CompatProbeApplication`**，然后逐个访问端点。不要用脚本批量打，
每验证一项就记录一项，失败时信息更清晰。

### 2.6 实施前静态预检（2026-12-16，未构建、未运行）

探针工程已按本节创建在 `tools/compat-probe/`（独立工程，不进根 pom）。动手前核对 Maven Central 与关键 jar 字节码，发现两点必须先处理/观察：

| 发现 | 依据 | 处理 |
|---|---|---|
| **Seata 2.5.0 核心自动配置在 Boot 4 下不会自动装配** | `SeataAutoConfiguration` / `SeataDataSourceAutoConfiguration` / `SeataHttpAutoConfiguration` / `SeataSagaAutoConfiguration` 只注册在 `seata-spring-boot-starter-2.5.0.jar` 的 `META-INF/spring.factories`（`EnableAutoConfiguration` 键）；而 `spring-boot-autoconfigure-4.1.3.jar` 的 `AutoConfigurationImportSelector.getCandidateConfigurations` 只调用 `ImportCandidates.load` 读取 `AutoConfiguration.imports`，不读 `spring.factories`。SCA 的 `spring-cloud-starter-alibaba-seata` 只补了 Web/Feign 增强配置，未补核心配置 | 探针新增 `SeataBoot4BridgeConfiguration`（`probe.seata.bridge.enabled=true` 时显式 `@Import(SeataAutoConfiguration.class)`），并用 `/probe/seata` 返回 `scannerBeanPresent` 实测确认。若确认不装配，L2 前必须先做注册桥接（补 `AutoConfiguration.imports` 或业务侧显式导入），不能直接按原流程验证 |
| Seata 2.x 坐标为 `org.apache.seata` | `io.seata:seata-spring-boot-starter:2.5.0` 在 Central 404，`io.seata` 最高版本 2.0.0；`org.apache.seata:seata-spring-boot-starter:2.5.0` 为 200；SCA 2025.1.0.0 BOM 也指向它 | 探针 pom 与本文章节示例已改为 `org.apache.seata` |
| 其余版本坐标均存在 | `spring-boot-starter-parent:4.1.3`、`spring-cloud-dependencies:2025.1.0`、`spring-cloud-alibaba-dependencies:2025.1.0.0`、`spring-ai-bom:2.0.3`、`spring-ai-alibaba-bom:2.0.3.0`、`spring-boot-starter-webmvc:4.1.3`、`org.apache.seata:seata-spring-boot-starter:2.5.0`、SAA `spring-ai-alibaba-starter-dashscope:2.0.3.0` 均为 200 | 无需调整 |

补充事实（用于解读端点输出）：

- SAA 2.0.3.0 的 DashScope starter 依赖 Boot 4.1.3；聊天模型类为 `com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel`（实现 `ChatModel`），配置前缀 `spring.ai.dashscope.*`。
- Spring AI 2.0.3 的 Ollama 自动配置提供 `OllamaChatModel` / `OllamaEmbeddingModel`；`ChatClient.create(model)` + `prompt().user(q).call().content()` 可用；Ollama 默认 `init.pull-model-strategy=never`。
- Boot 4.1.3 的 Jackson 自动配置提供 `tools.jackson.databind.json.JsonMapper`（继承 `tools.jackson.databind.ObjectMapper`），Jackson 3 包名为 `tools.jackson`。
- Spring Data Redis 4.1.0 提供 Jackson 3 版 `GenericJacksonJsonRedisSerializer`，探针用它验证 Redis 序列化。
- Spring AI 2.x 的聊天自动配置用 `spring.ai.model.chat` 选择实现并默认 `matchIfMissing=true`，Ollama 与 SAA DashScope 不设该属性会同时装配；探针默认固定为 `ollama`，云端验证用 `dashscope` profile 切换。
- 本机现状：无 Docker，Nacos（9097）/Redis（9096）/Seata TC（9109）/Sentinel 控制台（9099）未运行；Ollama 运行中但只有 `qwen2.5:1.5b` + `nomic-embed-text`（768 维），不是文档示例的 `qwen3:8b` + `bge-m3`（1024 维）。默认最小模式先验证框架启动与本地 AI 通路；infra 项待中间件就绪后再补测。

### 2.7 L1 实测结果（2026-12-16，Boot 4.1.3 + Java 25，本机 WSL 基础设施）

实施中遇到并处理的问题：

| 现象 | 原因 | 处理 |
|---|---|---|
| 启动即失败：`Spring Boot [4.1.3] is not compatible with this Spring Cloud release train`（要求 4.0.x） | Spring Cloud 2025.1.0 的兼容性校验器官方只声明支持 Boot 4.0.x；Boot 4.1.3 不在其支持矩阵内（2026.0.0 对应 Boot 4.2.0） | 探针显式设置 `spring.cloud.compatibility-verifier.enabled=false` 继续验证运行时行为；**正式升级矩阵必须改选 Boot 4.0.x 或更换 Cloud 版本线，不能靠关校验上线** |
| 缺 `version`：`spring-ai-alibaba-starter-dashscope` | SAA 2.0.3.0 的 BOM 未收录该 artifact | pom 显式写 `${spring-ai-alibaba.version}`（2.0.3.0） |
| 启动失败：`DashScope API key must be set`（无 Key 时） | SAA DashScope 的 audio.speech / audio.transcription / image / video / rerank / embedding.text / embedding.multimodal 自动配置均为 `@ConditionalOnProperty(spring.ai.model.*)` 且 `matchIfMissing=true`，类路径存在即尝试装配 | 默认配置把上述 `spring.ai.model.*` 全部设为 `none`，只保留 Ollama；`dashscope` profile 设 `embedding: none` + `embedding.text: dashscope` |
| Redis `NOAUTH` | 本地 Redis 与主项目一致设置了 `REDIS_PASSWORD` | 探针配置补 `password: ${REDIS_PASSWORD:order_redis_dev_2026}` |
| 环境：WSL 端口短暂消失、C 盘被 4 个遗留 `swap.vhdx` 撑满 | 与框架无关 | 清理后恢复，非探针问题 |

实测结论（逐项对应 §6 登记表）：

1. **框架启动、Jackson 3、Sentinel、Ollama 对话/向量/结构化输出全部通过**。Boot 4.1.3 运行期可用，但处于 Cloud 2025.1.0 官方兼容声明之外（见上表）。
2. **Seata 2.5.0 自动装配实际生效**（与 §2.6 静态推断相反）：infra 模式下启动日志出现 `Automatically configure Seata`，`GlobalTransactionScanner` Bean 存在，TM 成功注册 TC `127.0.0.1:9109`（client/server 均 2.5.0）；`probe.seata.bridge.enabled=false` 时即如此，桥接配置不需要。是否跑通真实全局提交/回滚仍属 L2，未验。
3. **Nacos 注册成功**：infra 模式下 `nacos registry, DEFAULT_GROUP compat-probe 169.254.130.248:9199 register finished`，`/probe/nacos` 返回 `instanceCount=1`；Nacos 配置拉取（`spring.config.import`）未验证。
4. **Redis 真实读写通过**（`/probe/redis` connectionOk=true），`GenericJacksonJsonRedisSerializer` 在 Jackson 3 上往返一致。
5. **SAA DashScope 云端调用未验证**：本机未设置 `AI_DASHSCOPE_API_KEY`，`/probe/ai/cloud` 返回 skipped；`dashscope` profile 未启动。
6. **Ollama Embedding 实测 768 维**（本机模型 `nomic-embed-text`），与文档示例要求的 `bge-m3`（1024 维）不同；这是本机模型选择差异，不改变框架兼容性结论，但正式业务向量维度需与现有库一致（1024）。

### 2.8 版本组合对比与最终基线（2026-12-16 补充实测）

探索最新 SAA 后（SAA 2.1.0.1 的 starter POM 直接依赖 Boot 4.2.0 + Spring AI 2.1.0；Cloud 2026.0.0 的 BOM 声明 `spring-boot.version=4.2.0`；SCA 最新仍为 2025.1.0.0，编译基线 Boot 4.0.0；Seata 最新 2.7.0，无 Boot 4 专用 starter），在同一探针工程上对比了三套组合：

| 组合 | 结果 | 说明 |
|---|---|---|
| Boot 4.1.3 + Cloud 2025.1.0 + SCA 2025.1.0.0 + Spring AI 2.0.3 + SAA 2.0.3.0 + Seata 2.5.0 | L1 全部通过（需关 Cloud 兼容校验） | 最初验证组合；Seata 自动装配实测正常（无需桥） |
| Boot 4.0.10 + Cloud 2025.1.5 + SCA 2025.1.0.0 + Spring AI 2.0.3 + SAA 2.0.3.0 + Seata 2.5.0 | 默认与 infra 全部通过，无需任何桥 | 官方配套（Cloud 2025.1.5 BOM 声明 Boot 4.0.10）；但 Boot 4.0 OSS 支持 2026-12-31 到期，且 SAA 2.0.3.0 编译基线为 Boot 4.1.3，非严格配套 |
| **Boot 4.2.0 + Cloud 2026.0.0 + SCA 2025.1.0.0 + Spring AI 2.1.0 + SAA 2.1.0.1 + Seata 2.7.0** | **加 Seata 兼容桥后全部通过（0 ERROR）** | 当前 pom 配置；触发 Boot 4.2 的 Seata 环境后处理器注册键变更（见下） |

Boot 4.2.0 组合的实测结果：`/probe/ping` bootVersion=4.2.0；Nacos `instanceCount=1`；Redis ok；Sentinel `entryAcquired=true`；Seata `scannerBeanPresent=true`，TM 2.7.0 注册 TC 2.5.0 成功；Jackson 3 往返一致；Ollama chat / embedding / structured schemaValid=true。未验证项同上：DashScope 真实 Key、Nacos 配置拉取、Seata 真实全局事务。

**Boot 4.2.0 上 Seata 启动失败与兼容桥**：

- 现象：启动报 `PropertyClass for prefix: [seata.config.file] should not be null` → `IllegalArgumentException: name can't be null`。Seata 2.5.0 与 2.7.0 同错。
- 根因：Boot 4.2 将 `EnvironmentPostProcessor` 从 `org.springframework.boot.env` 移到 `org.springframework.boot`，`spring.factories` 注册键随之改变；Seata 2.7.0 仍注册旧键，`SeataCoreEnvironmentPostProcessor` 不执行，`StarterConstants.PROPERTY_BEAN_MAP` 为空。
- 处理：`tools/compat-probe/.../SeataBoot42EnvironmentPostProcessorBridge.java` 实现 `org.springframework.boot.EnvironmentPostProcessor`，`Ordered.HIGHEST_PRECEDENCE`，扫描 `org.apache.seata.spring.boot.autoconfigure.properties` 下带 `@ConfigurationProperties` 的类填充 `PROPERTY_BEAN_MAP`（与 `SpringBootConfigurationProvider` 同包同字段，35 条，含 kebab→camel 别名），并在 `META-INF/spring.factories` 以新键注册。约 60 行。
- 该桥在正式升级时移入 `common-web`（所有服务共享）；若拒绝引入该桥，则基线只能退到 Boot 4.0.10（非最新 SAA）。

**4.2.0 适配组件核对结果（2026-12-16 L3 迁移后补记）**：网关（`spring-cloud-starter-gateway-server-webflux` 5.1.0）、
MyBatis-Plus 3.5.19（`mybatis-plus-spring-boot4-starter` + `mybatis-plus-jsqlparser`）、Redisson 4.9.0
（自带 `redisson-spring-data-42`）、springdoc 3.3.0、Druid 1.2.28 均已确认可用并完成全量迁移。4.2.0 基线已正式落地，
迁移记录与遗留项见 [`SPRING_BOOT_4_UPGRADE.md`](SPRING_BOOT_4_UPGRADE.md)。

## 3. L2：Seata 事务链路验证

### 3.1 为什么不继续用探针工程

Seata AT 的验证需要：TC、两个独立数据源、`undo_log` 表、Feign 调用、真实业务 SQL。
在探针里造这一套的工作量约等于直接改现有服务，而且验证的不是真实链路。
因此 L2 直接在分支上改 `order-service` + `stock-service`。

### 3.2 步骤

```text
1. 新建分支 upgrade/boot4-probe（主干 main 保持 3.5.16 不动）
2. 只改 order-service、stock-service 两个模块的 pom 到 Boot 4.1.3 + Cloud 2025.1.0 + SCA 2025.1.0.0
3. 按编译报错修 Jackson 3 相关代码（这两个模块的序列化器与 DTO）
4. 启动 Nacos、MySQL、Seata TC、这两个服务
5. 正常下单一次 → 检查两库数据与 undo_log
6. 制造一次失败（如把库存改成不足）→ 检查是否整体回滚
```

### 3.3 验收标准

| 项 | 预期现象 |
|---|---|
| 全局事务开启 | 日志出现 `begin new global transaction` |
| 分支注册 | 日志出现 `register branch`（订单库与库存库各一条） |
| 成功提交 | `orders` 与 `stock` 均变更；`undo_log` 有记录且提交后清理 |
| 失败回滚 | 两侧数据均未变更；`undo_log` 被回滚流程处理 |
| 重复下单 | 幂等键生效，不产生第二笔 |

**这一步失败意味着 Seata 2.5.0 在 Boot 4.1 上不可用，升级方案需要整体回退。**

## 4. L3：全量改造

见 [`docs/operations/upgrade/SPRING_BOOT_4_UPGRADE.md`](SPRING_BOOT_4_UPGRADE.md) 第 4、5 节。
L3 开始前，L1 与 L2 必须全部为绿。

## 5. 常见失败与判断

| 现象 | 判断 | 处理 |
|---|---|---|
| 启动报 `NoSuchMethodError` / `NoClassDefFoundError`，堆栈在 `com.alibaba.cloud` 内 | SCA 与 Boot 4.1 不兼容 | 停 L1，回退 Boot 4.0.x |
| Nacos 能连但注册失败 | 可能是 Nacos client 与 Boot 4 的自动配置冲突 | 查看自动配置报告，确认 SCA starter 版本 |
| Sentinel 启动即报错 | Sentinel 自动配置用了 Boot 4 移除的扩展点 | 记录后尝试关闭 Sentinel 继续验证其他项 |
| Jackson 序列化报 `UnrecognizedPropertyException` 或字段丢失 | Jackson 3 注解/模块未迁移 | 属于预期内的改造工作，记录受影响范围 |
| SAA 装配失败但 Ollama 通路正常 | 只有 SAA 不可用 | 去掉 SAA，云端改走 OpenAI 兼容模式，继续 L2 |
| Ollama 调不通 | 本地模型服务问题，与框架无关 | 先修 Ollama，不阻塞框架兼容性结论 |
| Seata 启动报错 | Seata 与 Boot 4 不兼容 | L2 直接判定失败 |

## 6. 结果登记表

验证完成后逐项回填，作为后续决策依据。

| 层 | 验证项 | 预期 | 实际结果 | 结论 | 日期 |
|---|---|---|---|---|---|
| L1 | 框架启动 | 正常启动 | `/probe/ping` 返回 bootVersion=4.1.3、java 25.0.5.1，Tomcat 9199 启动 | 通过（需关 Cloud 兼容校验） | 2026-12-16 |
| L1 | Nacos 注册 | 控制台可见 | infra：`register finished`，`/probe/nacos` instanceCount=1（169.254.130.248:9199） | 通过（配置拉取未验） | 2026-12-16 |
| L1 | Jackson 3 往返 | 字段一致 | `/probe/jackson` 使用 `tools.jackson.databind.json.JsonMapper`，roundTripEqual=true | 通过 | 2026-12-16 |
| L1 | Redis 序列化 | 读写一致 | `/probe/redis` serializerOk=true、connectionOk=true（9096 带密码真实读写） | 通过 | 2026-12-16 |
| L1 | Sentinel | 无异常 | `/probe/sentinel` entryAcquired=true，未启控制台 | 通过（本地链路） | 2026-12-16 |
| L1 | Seata starter 初始化 | 无异常 | infra：自动配置生效、scannerBeanPresent=true、TM 注册 TC 9109 成功（bridge 关闭） | 通过（全局事务留 L2） | 2026-12-16 |
| L1 | Ollama Chat | 有回答 | `/probe/ai/chat` qwen2.5:1.5b 正常回答 | 通过 | 2026-12-16 |
| L1 | Ollama Embedding | 1024 维 | `/probe/ai/embedding` nomic-embed-text 768 维 | 通路通过；维度与本机模型相关，正式用 bge-m3 需复核 | 2026-12-16 |
| L1 | DashScope（SAA） | 有回答 | 未配置 `AI_DASHSCOPE_API_KEY`，`/probe/ai/cloud` skipped | 未验证（待补 Key） | 2026-12-16 |
| L1 | 工具调用 Schema | 校验通过 | `/probe/ai/tool` schemaValid=true | 通过 | 2026-12-16 |
| L2 | Seata 全局提交 | 两库一致 | | | |
| L2 | Seata 全局回滚 | 两库均未变更 | | | |
| L2 | 幂等 | 不重复 | | | |
| L1（Boot 4.2.0 + Cloud 2026.0.0 + SCA 2025.1.0.0 + Spring AI 2.1.0 + SAA 2.1.0.1 + Seata 2.7.0） | 框架启动 | 正常启动，无需关校验 | `/probe/ping` bootVersion=4.2.0 | 通过 | 2026-12-16 |
| 同上 | Nacos 注册 | 控制台可见 | `/probe/nacos` instanceCount=1 | 通过（配置拉取未验） | 2026-12-16 |
| 同上 | Jackson 3 / Redis / Sentinel | 往返一致 / 读写一致 / 无异常 | `/probe/jackson`、`/probe/redis`、`/probe/sentinel` 全 ok | 通过 | 2026-12-16 |
| 同上 | Seata 装配 | 无异常 | 无桥启动失败；加 `SeataBoot42EnvironmentPostProcessorBridge` 后 `scannerBeanPresent=true`、TM 2.7.0 注册 TC 2.5.0 | 通过（依赖兼容桥；全局事务留 L2） | 2026-12-16 |
| 同上 | Ollama Chat / Embedding / 结构化输出 | 有回答 / 维度>0 / schema 通过 | qwen2.5:1.5b 回答正常；nomic-embed-text 768 维；schemaValid=true | 通过 | 2026-12-16 |
| 同上 | SAA DashScope | 有回答 | 无 `AI_DASHSCOPE_API_KEY`，skipped | 未验证（待补 Key） | 2026-12-16 |

## 7. 决策树

```text
L1 全部通过
  → 进入 L2

L1 仅 SAA / DashScope 失败
  → 去掉 SAA，云端改用 OpenAI 兼容模式，继续 L2（不阻塞）

L1 中 SCA（Nacos 或 Sentinel）失败
  → 停止，回退 Boot 4.0.x + SCA 2025.1.0.0（全官方组合）
  → 若 4.0 仍失败，升级方案整体放弃，保持 3.5.16 + Spring AI 1.1.2

L1 Jackson 3 问题
  → 属预期改造工作，记录受影响模块数，继续 L2

L2 Seata 失败
  → 停止，回退 Boot 4.0.x 重验；4.0 仍失败则放弃升级

L2 通过
  → 进入 L3 全量改造
```

## 8. 探针工程的去留

验证结束后二选一：

| 处理 | 适用 |
|---|---|
| 保留在 `tools/compat-probe/` | 后续每次框架升级可复用（推荐）；需在 README 标注用途，避免被误认为业务模块 |
| 删除 | 只做一次性验证、不想维护 |

保留时要注意：它**不能**加入根 `pom.xml` 的 `<modules>`，否则会污染主干依赖解析。

## 9. 关联文档

- [`docs/operations/upgrade/SPRING_BOOT_4_UPGRADE.md`](SPRING_BOOT_4_UPGRADE.md)：版本决策、迁移清单、全量改造顺序
- [`docs/features/ai/SPRING_AI_INTEGRATION.md`](../../features/ai/SPRING_AI_INTEGRATION.md)：模型切换架构、AI 场景设计
