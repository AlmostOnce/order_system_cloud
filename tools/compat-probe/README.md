# compat-probe

Spring Boot 4.x 框架兼容性最小探针，**不是业务模块**。

- 独立 Maven 工程：不继承根 `pom.xml`，也不加入根 `pom.xml` 的 `<modules>`。
- 当前生效组合（2026-12-16 实测）：Spring Boot 4.2.0 + Spring Cloud 2026.0.0 + Spring Cloud Alibaba 2025.1.0.0 + Spring AI 2.1.0 + Spring AI Alibaba 2.1.0.1 + Seata 2.7.0。此前在 4.1.3 / 4.0.10 组合上的结论保留在下方「历史实测」中作对照。
- 方案来源：`docs/operations/upgrade/SPRING_BOOT_4_UPGRADE.md`、`docs/operations/upgrade/FRAMEWORK_COMPAT_PROBE.md`。
- 验证结论回填到 `FRAMEWORK_COMPAT_PROBE.md` 第 6 节登记表；本工程不承载业务逻辑，也不修改任何业务库。

## 目录

```text
tools/compat-probe/
├── pom.xml
├── README.md
└── src/main/
    ├── java/com/hbue/ordering/probe/
    │   ├── CompatProbeApplication.java                  启动类
    │   ├── ProbeController.java                         11 个验证端点
    │   ├── SeataBoot42EnvironmentPostProcessorBridge.java  Boot 4.2.0 必需的 Seata 兼容桥（无开关，扫描 Seata 属性类填充 PROPERTY_BEAN_MAP）
    │   └── SeataBoot4BridgeConfiguration.java           旧 4.1.x 显式桥（仅 probe.seata.bridge.enabled=true 时生效，4.2.0 下已被上方的 EnvironmentPostProcessor 桥取代）
    └── resources/
        ├── META-INF/spring.factories                    注册 Boot 4.2.0 新键 org.springframework.boot.EnvironmentPostProcessor
        ├── application.yml                   默认最小启动模式（不依赖外部中间件，AI 走 Ollama）
        ├── application-infra.yml             infra profile（连接 Nacos / Redis / Seata）
        └── application-dashscope.yml         dashscope profile（切到 SAA DashScope 验证云端通路）
```

## 运行前置条件

| 依赖 | 地址 | 默认模式 | infra profile |
|---|---|---|---|
| JDK | Temurin 25 | 必需 | 必需 |
| Ollama | `127.0.0.1:11434` | 需要（`/probe/ai/*`） | 需要 |
| Nacos | `127.0.0.1:9097` | 不需要 | 需要 |
| Redis | `127.0.0.1:9096` | 不需要（`/probe/redis` 会失败） | 需要 |
| Seata TC | `127.0.0.1:9109` | 不需要 | 桥接验证时需要 |
| Sentinel 控制台 | `127.0.0.1:9099` | 不需要 | 可选 |

本机模型：当前安装的是 `qwen2.5:1.5b`（聊天）与 `nomic-embed-text`（向量，768 维），与方案文档示例的 `qwen3:8b` + `bge-m3`（1024 维）不同。模型差异只影响回答质量与向量维度，不影响框架兼容性结论；切回原模型只需改 `application.yml` 中两个 model 值。

## 启动方式

1. **IDEA**：将 `tools/compat-probe` 作为独立 Maven 工程打开，运行 `CompatProbeApplication`。
2. **infra 模式**：运行参数加 `--spring.profiles.active=infra`。
3. **dashscope 模式**：设置 `AI_DASHSCOPE_API_KEY` 后，运行参数加 `--spring.profiles.active=dashscope`（可与 infra 组合）。
4. **Seata 桥接验证**：在 infra 基础上再加 `--probe.seata.bridge.enabled=true`。

> 命令行构建（`mvn -f tools/compat-probe/pom.xml ...`）需遵守根 `AGENTS.md` 的构建约束，由项目负责人明确授权后执行；本工程文档不代替授权。

## 端点与通过标准

| 端点 | 验证项 | 通过标准 | 依赖 |
|---|---|---|---|
| `GET /probe/ping` | 框架启动 | `status=ok`，返回 `bootVersion=4.2.0`、Java 版本与 profile | 无 |
| `GET /probe/nacos` | Nacos 注册与配置拉取 | `status=ok` 且 `instanceCount >= 1`；配置拉取看 `sampleKeyPresent=true` | Nacos（infra） |
| `GET /probe/jackson` | Jackson 3 序列化往返 | `status=ok` 且 `roundTripEqual=true`（含 Instant / LocalDate / 枚举 / 嵌套 / 集合） | 无 |
| `GET /probe/redis` | Redis 序列化器 + 连接 | `serializerOk=true` 且 `connectionOk=true` | Redis（连接部分） |
| `GET /probe/sentinel` | Sentinel 自动配置 | `status=ok` 且 `entryAcquired=true` | 无 |
| `GET /probe/seata` | Seata starter 装配 | 见下方「已知预检结论」；`scannerBeanPresent` 为观察值 | Seata（桥接时） |
| `GET /probe/ai/chat` | 本地 Ollama LLM | `status=ok` 且 `answer` 非空 | Ollama |
| `GET /probe/ai/embedding` | 本地 Ollama Embedding | `status=ok` 且 `dimensions > 0`（bge-m3 应为 1024） | Ollama |
| `GET /probe/ai/cloud` | SAA DashScope 通路 | 配置 `AI_DASHSCOPE_API_KEY` 后 `status=ok` 且 `answer` 非空 | DashScope Key |
| `GET /probe/ai/tool` | 结构化输出 Schema 校验 | `status=ok` 且 `schemaValid=true` | Ollama |

未启动基础设施时的预期结果：默认 profile 下 `nacos`、`seata` 为 `skipped`，`redis` 的连接部分为 `fail`（序列化部分仍可单独成功）；其余端点应全部 `ok` 或按依赖说明 `skipped`。

## 静态预检结论（实施前已核对 Maven Central 与 jar 字节码，未运行构建）

1. **版本坐标全部存在**：`spring-boot-starter-parent:4.1.3`、`spring-cloud-dependencies:2025.1.0`、`spring-cloud-alibaba-dependencies:2025.1.0.0`、`spring-ai-bom:2.0.3`、`spring-ai-alibaba-bom:2.0.3.0`、`spring-boot-starter-webmvc:4.1.3` 均在 Maven Central 返回 200。
2. **Seata 坐标需修正**：Seata 2.x 已迁移到 Apache，正确坐标为 `org.apache.seata:seata-spring-boot-starter:2.5.0`；方案文档原写的 `io.seata:seata-spring-boot-starter:2.5.0` 在 Central 为 404（`io.seata` 最新仅 2.0.0）。SCA 2025.1.0.0 的 BOM 自身也指向 `org.apache.seata`。
3. **Seata 预检推断（已实测更正）**：静态阶段曾判断 Seata 2.5.0 自动配置只注册在 `META-INF/spring.factories`、Boot 4 只读 `AutoConfiguration.imports`，预期 `GlobalTransactionScanner` 不装配。**运行实测（infra profile，`probe.seata.bridge.enabled=false`）否定了该推断**：启动日志出现 `Automatically configure Seata`，`/probe/seata` 返回 `scannerBeanPresent=true`，TM 成功注册 TC `127.0.0.1:9109`（client/server 2.5.0）。因此桥接配置不是必需项，保留作为兜底与证据对照。
4. **SAA 2.0.3.0 基于 Boot 4.1.3 构建**：`spring-ai-alibaba-starter-dashscope` 的 pom 明确依赖 `spring-boot-starter:4.1.3`；其配置前缀为 `spring.ai.dashscope.*`（与 `application.yml` 一致）。聊天模型类为 `com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel`（实现 `ChatModel`）。
5. **Spring AI 2.0.3 Ollama 装配类存在**：`OllamaChatModel` / `OllamaEmbeddingModel` 自动配置类均在 `AutoConfiguration.imports` 中；属性前缀 `spring.ai.ollama.*`，默认 `init.pull-model-strategy=never`。
6. **Boot 4 Jackson 自动配置 bean 类型**：提供的是 `tools.jackson.databind.json.JsonMapper`（继承 `tools.jackson.databind.ObjectMapper`）；`Jackson` 包名为 `tools.jackson`，与 Jackson 2 的 `com.fasterxml.jackson` 不同。
7. **Spring Data Redis 4.1.0** 提供 Jackson 3 版 `GenericJacksonJsonRedisSerializer`，探针用它验证 Redis 序列化；旧 `GenericJackson2JsonRedisSerializer` 仍在但属于 Jackson 2 线。
8. **Spring AI 2.x 同时存在多个实现时会争用 ChatModel**：Ollama 与 SAA DashScope 的聊天自动配置都带 `@ConditionalOnProperty(name="spring.ai.model.chat")`（Ollama `havingValue=ollama`，SAA `havingValue=dashscope`，均 `matchIfMissing=true`），不设置该属性时两个实现都会尝试装配。因此默认配置固定为 `ollama`，云端验证通过 `dashscope` profile 切换，避免 ChatClient.Builder 多候选干扰最小验证结论。

## 实测结果（2026-12-16，当前组合 Boot 4.2.0 基线）

环境：JDK 25（Temurin 25.0.5.1）、Maven 3.9.11、Ollama（11434）；WSL 内 Docker 运行 MySQL/Redis/Nacos/Seata TC/RocketMQ/Mongo/ES，端口转发至 Windows 的 9095/9096/9097/9098/9108/9109 等；Sentinel 控制台 9099 未运行。

```bash
mvn -f tools/compat-probe/pom.xml -B -DskipTests package
# 默认最小模式
java -jar target/compat-probe-1.0.0-SNAPSHOT.jar
# infra 模式（Nacos / Redis / Seata / Sentinel）
java -jar target/compat-probe-1.0.0-SNAPSHOT.jar --spring.profiles.active=infra
```

| 验证项 | 结果 | 证据 |
|---|---|---|
| 框架启动 | 通过 | `/probe/ping` ok，`bootVersion=4.2.0`；Cloud 2026.0.0 的 BOM 声明 Boot 4.2.0，无需关闭兼容性校验 |
| Nacos 注册 | 通过 | infra：`instanceCount=1`（`http://169.254.130.248:9199`）；配置拉取（`spring.config.import`）未验 |
| Jackson 3 | 通过 | `/probe/jackson` `tools.jackson.databind.json.JsonMapper`，`roundTripEqual=true` |
| Redis | 通过 | `/probe/redis` `serializerOk=true`、`connectionOk=true` |
| Sentinel | 通过 | `/probe/sentinel` `entryAcquired=true` |
| Seata | 通过（需兼容桥） | 不加桥启动失败，报 `PropertyClass for prefix: [seata.config.file] should not be null`；加 `SeataBoot42EnvironmentPostProcessorBridge` 后 `/probe/seata` `scannerBeanPresent=true`，TM 2.7.0 注册 TC 2.5.0 成功（`xid=null` 属正常，无全局事务） |
| Ollama Chat | 通过 | `qwen2.5:1.5b` 回答正常 |
| Ollama Embedding | 通过（768 维） | `nomic-embed-text` 返回 768 维 |
| Ollama 结构化输出 | 通过 | `/probe/ai/tool` `schemaValid=true` |
| SAA DashScope | 未验证 | 未配置 `AI_DASHSCOPE_API_KEY`，`/probe/ai/cloud` skipped |

**Seata 在 Boot 4.2.0 上失败的根因**：Boot 4.2 把 `EnvironmentPostProcessor` 从 `org.springframework.boot.env` 移到 `org.springframework.boot`，`spring.factories` 的注册键随之改变；Seata 2.7.0 仍以旧键注册 `SeataCoreEnvironmentPostProcessor`，导致其不执行，`StarterConstants.PROPERTY_BEAN_MAP` 为空。兼容桥以新键注册、优先级 `HIGHEST_PRECEDENCE`，扫描 `org.apache.seata.spring.boot.autoconfigure.properties` 下带 `@ConfigurationProperties` 的 35 个类并填充该 Map（含 kebab→camel 别名）。该桥正式落地时应移入公共模块，而非保留在探针工程。

其他配置注意：SAA DashScope 的 audio.speech / audio.transcription / image / video / rerank / embedding.text / embedding.multimodal 自动配置默认 `matchIfMissing=true`，无 API Key 时会启动失败；默认配置需全部设为 `spring.ai.model.*=none`；`dashscope` profile 设 `embedding: none` + `embedding.text: dashscope`。另外 SAA BOM 2.1.0.1 同样未管理 `spring-ai-alibaba-starter-dashscope`，pom 需显式写版本。

## 历史实测（2026-12-16，已废弃的 4.1.3 / 4.0.10 组合）

环境：JDK 25（Temurin 25.0.5.1）、Maven 3.9.11、Ollama（11434）；WSL 内 Docker 运行 MySQL/Redis/Nacos/Seata TC/RocketMQ/Mongo/ES，端口转发至 Windows 的 9095/9096/9097/9098/9108/9109 等；Sentinel 控制台 9099 未运行。

```bash
# 历史命令（4.1.3 版本已不在 pom 中，仅供对照）
# 默认最小模式（不依赖外部基础设施）
java -jar target/compat-probe-1.0.0-SNAPSHOT.jar
# infra 模式（Nacos / Redis / Seata / Sentinel）
java -jar target/compat-probe-1.0.0-SNAPSHOT.jar --spring.profiles.active=infra
```

| 验证项 | 结果 | 证据 |
|---|---|---|
| 框架启动 | 通过（有条件） | `/probe/ping` ok；但 Spring Cloud 2025.1.0 兼容性校验器只声明支持 Boot 4.0.x，启动在 Boot 4.1.3 上被拒，探针已设 `spring.cloud.compatibility-verifier.enabled=false`。正式方案需改选 Boot 4.0.x 或 Cloud 版本线 |
| Nacos 注册 | 通过 | infra：`nacos registry ... register finished`，`/probe/nacos` instanceCount=1；配置拉取（`spring.config.import`）未验 |
| Jackson 3 | 通过 | `/probe/jackson` 使用 `tools.jackson.databind.json.JsonMapper`，roundTripEqual=true |
| Redis | 通过 | `/probe/redis` serializerOk=true、connectionOk=true（需 `spring.data.redis.password=${REDIS_PASSWORD:order_redis_dev_2026}`，否则 NOAUTH） |
| Sentinel | 通过 | `/probe/sentinel` entryAcquired=true |
| Seata | 通过（装配） | infra：`scannerBeanPresent=true`，TM 注册 TC 9109 成功；全局提交/回滚留 L2 |
| Ollama Chat | 通过 | `qwen2.5:1.5b` 回答正常 |
| Ollama Embedding | 通过（768 维） | `nomic-embed-text` 返回 768 维，与方案示例 bge-m3（1024 维）不同 |
| Ollama 结构化输出 | 通过 | `/probe/ai/tool` schemaValid=true |
| SAA DashScope | 未验证 | 未配置 `AI_DASHSCOPE_API_KEY`，`/probe/ai/cloud` skipped |

配置注意：SAA DashScope 的 audio.speech / audio.transcription / image / video / rerank / embedding.text / embedding.multimodal 自动配置默认 `matchIfMissing=true`，无 API Key 时会启动失败；默认配置需全部设为 `spring.ai.model.*=none`；`dashscope` profile 设 `embedding: none` + `embedding.text: dashscope`。另外 SAA BOM 2.0.3.0 未管理 `spring-ai-alibaba-starter-dashscope`，pom 需显式写版本。
