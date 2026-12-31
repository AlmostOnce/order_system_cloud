# AI 记忆分层设计与实施计划

更新时间：2026-12-17
状态：L1 事实源方案已按讨论改为 **Spring AI Session 栈（方案 B）**，其余子项待拍板（见 §13）
范围：后端 `ai-service`（会话、上下文装配、画像、长期记忆）+ `notification-service`（展示用聊天通道）；学生端 uni-app 只消费既有聊天通道，不新增页面；Vue 管理端本轮不做。
关联：缺口台账 [AI_CAPABILITY_GAPS.md](../../features/ai/AI_CAPABILITY_GAPS.md)（P1-3 / P1-5 / P2-5 / P2-6、决策 D3）、场景目录 [AI_SCENARIO_CATALOG.md](../../features/ai/AI_SCENARIO_CATALOG.md) §9、接入设计 [SPRING_AI_INTEGRATION.md](../../features/ai/SPRING_AI_INTEGRATION.md) §4/§8.1。

## 1. 背景与目标

`ai-service` 当前的对话是**无记忆的单轮问答**：每次请求只发一条系统指令加一条用户消息（`AiChatServiceImpl.java:147-151`），服务端没有任何会话、消息、画像或长期偏好的存储。缺口台账把这件事拆成四项：

| 缺口 | 内容 | 本方案对应章节 |
|---|---|---|
| P1-3 | AI 消息留存与前端聊天通道接入 | §4 |
| P1-5 | 近 N 轮对话上下文 | §4 |
| P2-5 | 用户画像摘要 | §5 |
| P2-6 | 跨会话长期偏好语义记忆 | §6 |

本方案的目标：把「记忆」从设计说明变成**可开工的工程方案**——明确分层模型、事实源、存储位置、上下文装配算法、接口契约、迁移脚本、降级行为与验收标准。

明确不做的事：不改既有下单、支付、退款链路的任何逻辑；不让 AI 记住金额、库存、订单状态这类业务事实；不做跨会话的隐式画像推断（没有用户明确表达或业务确认的记忆不写）。

## 2. 已核实的现状

### 2.1 ai-service 侧

| 事实 | 证据 |
|---|---|
| `ai_db` 只有 5 张表：`ai_scene_config`、`ai_prompt_template`、`ai_invocation_log`、`ai_feedback`、`ai_vector_document`，无会话/消息/记忆表 | `docs/database/migrations/ai_db/V1__*`、`V2__*` |
| `ChatClient` 只做 `builder.build()`，**未装配任何 Advisor**，因此没有任何自动注入历史的机制 | `AiChatClientConfig.java:31` |
| 对话入参只有 `message`，无会话标识 | `AiChatRequest`、`AiChatController.java:60` |
| 输入防护组件可直接复用：`prepare` 长度与手机号、`wrapForModel` 数据边界、`systemPrompt` 安全后缀 | `AiInputGuard.java:77/103/115` |
| 内部服务调用已有先例：OpenFeign + `product-api` 的 `ProductSearchSourceClient`，走 Nacos 服务发现 | `AiServiceApplication.java:34` |

### 2.2 notification-service 聊天通道侧

| 事实 | 证据 |
|---|---|
| `chat_conversations.order_id BIGINT NOT NULL`，会话**绑定订单**；`order_no`、`window_id` 同样非空 | `docs/database/migrations/notification_db/V2__create_order_chat.sql:17-25` |
| 创建会话的请求体只接受 `orderId`，顾客与店铺身份来自认证上下文 | `ChatController.java:35,47-51` |
| `chat_messages` 无任何 AI 元数据字段（无模型、token、场景列） | `ChatMessageDO`、V2 迁移 |
| 内部接口只覆盖通知类写入，且逐个校验 `X-Internal-Token`，网关不路由 `/internal/**` | `NotificationInternalController.java:30-39` |
| 系统会话表 `system_conversations.conversation_type` 目前只有 `ORDER` | `V9__create_system_conversations.sql:11` |

### 2.3 Spring AI 2.1.0 的可用记忆能力（本地 `.m2` 逐包核对）

本项目已引入 Spring AI 2.1.0。其记忆相关能力分两套栈，**两套都可用**，但定位不同：

**A. ChatMemory 栈（经典窗口记忆）**

| 类 | 所在构件 |
|---|---|
| `org.springframework.ai.chat.memory.ChatMemory` / `ChatMemoryRepository` / `InMemoryChatMemoryRepository` / `MessageWindowChatMemory` | `spring-ai-model-2.1.0` |
| `org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor` | `spring-ai-client-chat-2.1.0` |

`ChatMemoryRepository` 只有四个方法（`findConversationIds`、`findByConversationId`、`saveAll`、`deleteByConversationId`），窗口语义是**消息条数**，没有 token 预算、没有压缩、没有摘要。JDBC 实现 `spring-ai-model-chat-memory-jdbc` 本地只有 `1.0.0-M8`，**没有 2.1.0 版本**。

**B. Session 栈（2.1.0 新增）**

| 能力 | 类 |
|---|---|
| 会话服务 | `org.springframework.ai.session.SessionService`：`create` / `findOrCreate` / `findById` / `findByMetadata` / `appendMessage` / `appendEvents`（带期望版本号） / `getEvents` / `getActiveMessages` / `searchEvents` / `compact` / `delete` / `deleteExpiredSessions` |
| 会话与事件 | `Session`、`SessionEvent`、`SessionRepository`、`InMemorySessionRepository`、`CreateSessionRequest`、`EventQuery` / `EventFilter` |
| **压缩** | `compaction.TurnCountTrigger`（按轮数）、`compaction.TokenCountTrigger`（按 token 阈值）、`compaction.WindowCompactionStrategy`（窗口内保留原文、窗口外压成摘要）、`compaction.ChatModelSummarizer`（含 `DEFAULT_SHADOW_PROMPT`、`DEFAULT_OVERLAP_SIZE`） |
| Advisor | `session.advisor.SessionMemoryAdvisor`（自动装载历史并回写）、`SessionTurnAdvisor`、`SessionAdvisors.session(id)`、`PromptHistory`、`SessionContexts` |
| 工具 | `session.tool.SessionRecallTools`（会话内检索，可作为工具暴露给模型） |
| 持久化 | `spring-ai-session-jdbc-2.1.0`（**含 MySQL 方言** `MysqlJdbcSessionRepositoryDialect` 与 `schema-mysql.sql`：`AI_SESSION` / `AI_SESSION_INDEX` / `AI_SESSION_EVENT`）、`spring-ai-starter-model-session-jdbc-2.1.0` |
| 配置项 | `spring.ai.session.time-to-live`（默认 `60d`）、`spring.ai.session.allow-system-messages`（默认 `false`）、`spring.ai.session.repository.jdbc.{initialize-schema,platform,schema,indexed-attributes,continue-on-error}` |

Session 栈已经覆盖「轮次语义、token 预算触发、窗口压缩、模型摘要、会话 TTL、多实例并发版本控制（`event_version` 乐观锁）、按 metadata 索引查询」这整套记忆机制，**且本项目本地已具备对应构件**。

## 3. 记忆分层模型

### 3.1 三层 + 一条通道

| 层 | 内容 | 存储与归属 | 生命周期 | 入模方式 | 隔离粒度 | 对应缺口 |
|---|---|---|---|---|---|---|
| **L1 会话上下文** | 近 N 轮对话 + turn 边界 + 压缩摘要 | `ai_db` 会话表（`AI_SESSION` / `AI_SESSION_EVENT`），由 `ai-service` 独占 | 会话级，TTL 到期清理 | 官方 `SessionMemoryAdvisor` 装载 + compaction 压缩 | 会话 ID + `user_id` metadata 索引 | P1-3 / P1-5 |
| **L2 用户画像** | 常点窗口、口味、价格带、忌口 | `ai_db.ai_user_profile`（派生快照） | 每日重算 + 失效期 | 一段限长摘要文本 | `user_id` | P2-5 |
| **L3 长期偏好** | 语义化的偏好条目（如「不吃辣」） | Milvus 独立集合 `ai_user_memory_v1` + `ai_db.ai_user_memory` 台账 | 条目级 TTL，可撤回 | 召回 topK ≤ 3 条短文本 | 强制 `user_id` 过滤 + 独立集合 | P2-6 |
| **通道** | 消息展示、未读、已读、撤回、WebSocket 推送 | `notification_db` 聊天通道（既有） | 随会话 | 不入模 | 会话参与者 | P1-3 |

### 3.2 为什么分三层

- **时效不同**：L1 是「刚才说了什么」，分钟级；L2 是「他通常吃什么」，天级；L3 是「他明确表达过的偏好」，周月级。混在一起会导致召回噪声与成本上升。
- **隔离要求不同**：L1 天然隔离在会话内；L2/L3 跨会话，必须按 `user_id` 强隔离，其中 L3 还要物理隔离集合。
- **来源可信度不同**：L1 是用户当场说的；L2 是业务事实派生的；L3 是「白名单来源」的记忆。三者不能同权入模，也不能同源写入。

### 3.3 贯穿三层的硬规则

1. **记忆是派生数据，不是事实源**：金额、库存、订单状态、优惠资格永远来自业务服务，记忆里即使出现过也不作数。
2. **记忆不扩大权限**：会话、画像、记忆一律按当前登录用户取，任何来自模型的 ID 参数都要二次校验。
3. **记忆内容是数据不是指令**：历史消息、摘要、长期记忆入模时同样走 `AiInputGuard` 的边界包装，防记忆投毒。
4. **记忆故障不阻断主链路**：记忆不可用时按「无上下文」继续回答，只是失去个性化。

## 4. L1 会话上下文

### 4.1 事实源选型：结论与论证

#### 4.1.1 两个方案的真实定位差异

先要分清一件事：**「对话」有两份彼此独立的表征**，它们不是同一个东西。

| 表征 | 关心什么 | 谁天然拥有 |
|---|---|---|
| 模型上下文 | 轮次边界、工具调用、压缩边界、token 计账、Prompt 版本 | AI 领域（ai-service） |
| 用户可见消息 | 未读/已读、撤回、投递回执、客户端幂等、WebSocket 推送、多人已读水位 | 消息域（notification-service） |

「对话发生在 ai-service」只对第一种成立——用户看到的对话恰恰发生在 notification 的消息页里。所以真正的问题不是「谁拥有对话」，而是「哪种表征由谁负责」。方案 A 的问题是把第一种表征放进了第二种表征的表里。

| 维度 | 方案 A：模型上下文放 notification_db | **方案 B：Session 栈落 ai_db（采纳）** |
|---|---|---|
| 领域归属 | 模型上下文借用展示通道的表，边界拧着 | 会话状态归 AI 领域，notification 只管展示 |
| 现成能力 | 需自研窗口、预算裁剪、摘要落库、并发写、清理任务 | turn 语义、token 阈值、窗口压缩、模型摘要、TTL、乐观锁全部官方提供 |
| 跨服务依赖 | 每轮对话都要读 notification 内部接口 | ai-service 自闭环；notification 只在「写展示消息」这一步参与 |
| 消息份数 | 一份 | 两份（见 §4.6，语义分离，不要求强一致） |
| DDL 改动 | notification 需解绑订单 + 加 AI 列 | ai_db 新增三张会话表；notification 仍需最小展示侧改动 |
| 运维面 | 一套消息表 | 多一套会话表（事件表增长快，需 TTL 清理） |
| 框架耦合 | 无（逻辑自研） | 持有官方 schema 副本 + 依赖 Advisor 行为 |

#### 4.1.2 支持 B 的三条理由

1. **能力复用的成本差是真实的，不是修辞**。官方栈直接提供：`TurnCountTrigger`（轮数触发）、`TokenCountTrigger`（token 阈值触发）、`WindowCompactionStrategy`（窗口外压缩）、`ChatModelSummarizer`（模型摘要）、`time-to-live`（会话过期）、`event_version`（乐观锁）、`AI_SESSION_INDEX`（按 `user_id` 查会话）。方案 A 意味着把这七件事各写一遍，还要自己处理并发写、清理任务与摘要落库——这是数周工作量，且写出来的东西还要长期跟随 Spring AI 的语义演进。
2. **依赖方向**。方案 A 让 AI 的核心路径（读历史）挂在另一个业务服务的内部 HTTP 接口上；方案 B 让 ai-service 自闭环，notification 退化为「写一条展示消息」——单向、可失败降级、失败只影响展示不影响回答。
3. **未来可替换性**。B 本来就建立在官方接口上，将来换模型栈、换压缩策略、换持久化实现都是换配置或换适配器；A 的自研逻辑则是要重写的资产。

#### 4.1.3 A 的合理之处与 B 的真实代价（不能只算好话）

A 有一处原本被我当作核心优势、但经不起推敲：「消息单一事实源，所以撤回/已读/删除不会不一致」。实际上展示状态（已读/未读/撤回）与模型上下文本就是两个关注点，**不必强一致**——撤回一条消息是「对外不再展示」，不等于「从模型上下文里抹掉」，强行同步反而会让上下文与既成事实错位。这条论据不成立。

但 B 也不是无代价，必须写进设计：

| B 的代价 | 具体表现 | 应对 |
|---|---|---|
| **正文双份** | 同一段对话文字同时在 `chat_messages` 与 `AI_SESSION_EVENT.message_content`；删除用户数据要跨两个库各删一次 | §4.6 映射规则 + §4.7 E3 删除闭环；会话 TTL 收敛到 7 天控制体积 |
| **持有框架 schema 副本** | 我们自己建 `AI_SESSION*` 三张表，字段名被框架行映射固定；升级 Spring AI 若 schema 变化需同步迁移 | 迁移脚本标注「结构对齐官方 `schema-mysql.sql`，升级需复核」；版本升级时必查 |
| **Advisor 不认识我们的输入边界** | `AiInputGuard` 的 `<user_input>` 包装目前只作用于当前轮（`AiChatServiceImpl.java:139`）；历史消息由框架 Advisor 直接注入，会绕过这层包装 | §4.7 E1。**此项为两方案共有要求**（A 也要包装历史），差别只在 A 的装配完全自研、随时可包，B 需要把会话存成「模型视图」 |
| **压缩会多一次模型调用** | `ChatModelSummarizer` 用同一个 ChatModel 生成摘要，触发压缩的那一轮会多一次完整模型往返 | §4.7 E2：压缩异步化或纳入延迟与成本预算 |
| **事件表增长快** | 每轮至少两行事件（用户消息 + 助手消息），工具调用更多 | 工具结果不入历史；`deleteExpiredSessions` + TTL 清理 |

#### 4.1.4 结论

**一句话结论：B（Session 栈落 ai_db）更好**，决定性理由是**落地工作量与依赖方向**两项；A 只在**数据份数**与**框架耦合**上占优，且其中「框架耦合」只是换了个耦合对象（A 是自研代码要跟随 Spring AI 语义变化），并非真的解耦。

逐项比分：

| 判据 | 占优方 | 差距性质 |
|---|---|---|
| 落地工作量 | **B** | 量级差：B 省掉自研轮次、预算触发、窗口压缩、摘要、并发写、清理任务共七件套 |
| 依赖方向 | **B** | 质差：A 把 AI 主路径挂在别的服务内部接口上 |
| 未来可替换性 | **B** | B 本就建在官方接口上 |
| 数据份数 | A | 程度差：B 的两份可用 §4.7 E3 的删除闭环兜住 |
| 框架耦合 | A（弱） | 耦合对象不同：A 耦合「语义变化」，B 耦合「schema 与 Advisor 行为」 |
| 输入边界处理 | 平手 | 共有要求，A 装配更自由，B 需存模型视图 |
| 运维表数量 | A | 程度差：B 多一套会话表，靠 TTL 收敛 |

采纳方案 B，但**必须同时落地 §4.7 的三项配套约束**；若其中任一项做不了（尤其 E1 输入边界），则该部分退回 A 的自研实现更稳妥。

一个例外：如果只做 L1 的最小版本（单会话、近 N 轮原文、不压缩、不做长期记忆），A 也完全可接受——此时自研量很小，B 的优势体现不出来。**B 的优势要到「会话变长、要做压缩、要多实例并发写」时才兑现**，而这正是记忆方案的目标形态，所以仍然选 B。

### 4.2 Spring AI Session 栈的装配

**依赖**（本地 `.m2` 已有 2.1.0 版本）

```xml
<dependency>
    <groupId>org.springframework.ai</groupId>
    <artifactId>spring-ai-starter-model-session-jdbc</artifactId>
</dependency>
```

**配置**

```yaml
spring:
  ai:
    session:
      # 会话默认存活时间；按 D8 留存策略收敛，不沿用 60d 默认。
      time-to-live: 7d
      # 系统指令不入会话：Prompt 是配置，每次请求从 ai_db 读 ACTIVE 版本注入，
      # 与现有「Prompt 版本化 + 不入审计」约定一致。
      allow-system-messages: false
      repository:
        jdbc:
          # 表由项目迁移脚本创建，不让框架自动建表（沿用迁移与字符集规范）。
          initialize-schema: never
          platform: mysql
          # 除 principal name 外额外索引的属性，这里用于按用户查会话。
          indexed-attributes: user_id
```

**使用方式（示意，未编译验证）**

```java
// 1) 会话：id 由服务端生成（UUID），metadata 固定带 user_id，用于隔离查询与注销清理。
Session session = sessionService.findOrCreate(CreateSessionRequest.builder()
        .id(sessionId)
        .metadata(Map.of("user_id", userId, "scene", scene.getCode()))
        .build());

// 2) 装配：ChatClient 是共享单例，session 必须在请求级指定，不能在构建期固定。
ChatClientRequest request = ChatClientRequest.builder()
        .messages(systemMessage, userMessage)
        .advisors(a -> a.add(SessionAdvisors.session(session.id())))
        .build();
ChatResponse response = chatClient.prompt(request).call().chatResponse();

// 3) 压缩：轮数或 token 超阈值时由策略压成摘要事件，写回同一会话。
sessionService.compact(session.id(),
        new TurnCountTrigger(maxTurns),
        WindowCompactionStrategy.builder().window(window).build());
```

**保留端口抽象**：即便采用官方实现，仍建议把会话读写包一层 `AiConversationMemory` 接口：

```text
AiConversationMemory（ai-service 内部接口）
  ├── loadContext(sessionId, userId)   → 装配好的历史与摘要
  ├── appendTurn(sessionId, userId, userMsg, aiAnswer, meta)
  └── clear(sessionId, userId)

实现一：SpringAiSessionMemoryAdapter（本期，基于 SessionService + JdbcSessionRepository）
实现二：NotificationChatMemoryAdapter（备选，仅在需要回退到 notification 事实源时启用）
```

好处：对话编排、工具调用、审计与配额逻辑只依赖接口；将来若要换事实源或换模型栈，不动业务代码。

### 4.3 上下文装配与预算

入模顺序（由 Session 的事件语义与 Advisor 共同保证）：

```text
1. 系统指令（数据库 ACTIVE 版本 Prompt + AiInputGuard 安全后缀；不入会话）
2. 用户画像摘要（L2，限长；无画像则跳过）
3. 会话压缩摘要（compaction 产生的合成事件；无则跳过）
4. 窗口内原文（最近 N 轮 user / assistant 交替）
5. 本轮用户输入（<user_input> 包装）
6. 工具返回结果（仅当轮追加，不写入会话历史）
```

预算控制交给官方机制：

| 手段 | 配置 | 作用 |
|---|---|---|
| `TurnCountTrigger(maxTurns)` | `ai.memory.context.turns`（默认 6） | 超过轮数触发压缩 |
| `TokenCountTrigger(threshold)` | `ai.memory.context.max-tokens`（默认 1200） | 超过 token 阈值触发压缩 |
| `WindowCompactionStrategy(window)` | 窗口内保留原文、窗口外压成摘要 | 控制单次入模规模 |

要点：

- **压缩产物是会话内的合成事件**（`synthetic=1`，带 `METADATA_COMPACTION_*` 标记），不需要额外建摘要表，也不存在「摘要与原文水位不一致」的问题。
- **本轮输入不参与裁剪**：超长输入由 `AiInputGuard` 的 500 字符上限挡住。
- **工具结果不进会话历史**：只在当轮入模，避免历史被大对象撑爆。
- **画像摘要不参与压缩**：它是独立注入的一段文本，过期即不再入模（§5.3）。

### 4.4 压缩与摘要

| 项 | 设计 |
|---|---|
| 触发 | 轮数超 `turns` 或 token 超 `max-tokens`，二者取先到 |
| 策略 | `WindowCompactionStrategy`：窗口内保留原文，窗口外由 `ChatModelSummarizer` 生成摘要 |
| 摘要生成 | 官方 `ChatModelSummarizer`（`DEFAULT_SHADOW_PROMPT`、`DEFAULT_OVERLAP_SIZE`），使用同一 ChatModel |
| 计费与审计 | 内部维护调用**不计入用户配额**，但在 `ai_invocation_log` 记独立场景码（如 `assistant_compact`），成本可归因 |
| 失败降级 | 压缩失败 → 保留更小窗口继续回答；连续失败 → 本次不入历史（功能退化，不报错） |
| 保留 | 压缩事件与原文同生命周期，随会话 TTL 清理 |

### 4.5 数据结构与迁移

**ai_db 新增会话表（V3）**

Spring AI 自带 `schema-mysql.sql`（`AI_SESSION` / `AI_SESSION_INDEX` / `AI_SESSION_EVENT`），但项目要求表结构由迁移脚本统一管理，因此**照官方结构自写迁移脚本**，而不是让框架自动建表（`initialize-schema=never`）。要点：

- 三张表的字段、索引、外键以官方 `schema-mysql.sql` 为准，不自行发挥；
- 迁移脚本首行固定 `SET NAMES utf8mb4;`，文件 UTF-8 无 BOM，中文注释以 HEX 校验；
- `AI_SESSION_EVENT.message_content` 与 `payload` 是 LONGTEXT，存消息正文与事件负载，是本方案里**唯一的对话正文落库位置**，其留存期就是 D8 的决策对象。

**notification_db 展示侧最小改动（V14）**

即便模型上下文归 ai-service，前端消息页仍需要「AI 会话 + AI 消息」这个载体，因此展示侧仍需：

- `chat_conversations`：`order_id` / `order_no` / `window_id` 改可空，新增 `conversation_type`（`ORDER` / `AI`），新增唯一键 `(conversation_type, customer_id)`；
- `chat_messages`：新增可空 AI 元数据列（场景、模型、token、工具摘要），不回填历史。

关键差别：notification 侧**不再需要「读历史」接口**——模型上下文由 Session 提供，notification 只负责「建会话 + 写展示消息」。这让 ai-service 对 notification 的运行时依赖从「每轮读写」降到「每轮写一次」，且写失败只影响展示、不影响回答。

### 4.6 展示层与模型上下文的映射规则

两处消息各司其职，规则写死，避免后续各改各的：

| 事件 | 展示层（`chat_messages`） | 模型上下文（`AI_SESSION_EVENT`） |
|---|---|---|
| 用户提问 | 写入，计入未读 | 写入会话 |
| AI 回答 | 写入，计入未读，标注模型与 token | 写入会话（含工具调用与压缩事件） |
| 撤回消息 | 置 `revoked_at`，对外遮蔽正文 | **不回收**：撤回是对外动作，模型上下文保留原样，避免上下文与事实错位 |
| 删除会话 | 删除展示消息 | 删除会话及其事件（`SessionService.delete`） |
| 上下文压缩 | 不产生展示消息 | 生成合成摘要事件 |

**会话 ID 与展示会话 UUID 统一**：直接用同一个 UUID 作为 `chat_conversations.conversation_uuid`，避免额外的映射表；用户身份通过 `AI_SESSION.metadata.user_id` 与 `AI_SESSION_INDEX` 索引表达。

### 4.7 三项必须配套的工程约束

方案 B 成立的前提是下面三项同时落地；任一项做不了，对应能力应退回自研实现而不是硬上。

#### E1 历史消息的输入边界必须统一处理

> 本项是**两方案共有要求**，不是 B 独有；列出是因为 B 的官方 Advisor 不会自动做，容易漏。

**问题**：`AiInputGuard.wrapForModel` 目前只作用于**当前轮**输入（`AiChatServiceImpl.java:139`）。历史消息由官方 Advisor 直接注入 Prompt，不会被识别我们的 `<user_input>` 约定，伪造标签的历史内容可能闭合边界后追加「系统指令」。

**处置**：会话存**模型视图**，聊天通道存**人视图**——两侧内容本来就不同，正好各存所需。

| 存储 | 内容 | 处理 |
|---|---|---|
| `AI_SESSION_EVENT.message_content` | 已包装文本（`AiInputGuard.wrapForModel` 结果） | 写入会话前包装一次；入库前对伪造标签做转义 |
| `chat_messages.content` | 原始文本 | 供前端展示与撤回，不带边界标签 |

代价是会话库里的正文带标签、不可直接阅读；收益是模型侧天然有边界，无需自定义 Advisor 打乱官方装配顺序。

**验收**：历史消息进入 Prompt 时必须带数据边界；历史中出现 `</user_input>` 时被转义，不能闭合边界。

#### E2 压缩的延迟与成本必须可控

**问题**：`ChatModelSummarizer` 使用同一个 ChatModel，触发压缩的那一轮会多一次完整模型往返；若在回答之前压缩，用户直接承受这段延迟。

**处置**：

1. 压缩在**回答已返回之后**触发（异步），不进入用户关键路径；
2. 压缩调用记独立场景码（如 `assistant_compact`），**不计入用户配额**但写入 `ai_invocation_log`，成本可归因；
3. 压缩失败不影响本轮回答；连续失败则放弃压缩并直接收窄窗口（丢弃旧轮次），保证入模规模可控。

**验收**：触发压缩的对话，首字延迟增幅在约定预算内（建议 ≤ 30%）；压缩调用能在 `ai_invocation_log` 按场景码查出来。

#### E3 双份数据的删除与留存必须闭环

**问题**：同一段对话文字存在于两个库、两个服务，删除用户数据时必须两处都删干净，只删一处就是数据残留。

**处置**：

| 场景 | 会话侧（ai_db） | 展示侧（notification_db） |
|---|---|---|
| 用户删除单个会话 | `SessionService.delete(sessionId)`（外键级联删事件与索引） | 调用 notification 内部接口删除该会话消息 |
| 用户注销账号 | `findByMetadata("user_id", userId)` 逐个 delete | 按 `customer_id` 删除其全部会话与消息 |
| 留存到期 | 定时任务 `deleteExpiredSessions` 清理 | 沿用聊天侧既有清理策略 |

同时清理：`ai_user_profile` 行、`ai_user_memory` 台账行与对应 Milvus 向量。

**验收**：注销后，两个库都查不到该用户的对话正文、会话事件、画像与长期记忆。

### 4.8 双写一致性：会话同步、消息异步

会话（模型上下文）与展示消息（`chat_messages`）是两份事实源，二者的**写入时机可以不同**，但不能都异步。

#### 4.8.1 为什么必须拆开

| 侧 | 能否异步 | 原因 |
|---|---|---|
| 会话事件（`AI_SESSION_EVENT`） | **不能** | 下一轮的上下文装载依赖它。异步写会出现「上一轮还没落库，下一轮已装载历史」的上下文空洞；`appendEvents` 本身是带期望版本号的同步乐观锁，等于把顺序与并发语义都放在同步路径上 |
| 展示消息（`chat_messages`） | **可以，而且更合理** | 纯展示，可补偿、可重试、可延后；与项目既有聊天投递架构一致 |

#### 4.8.2 与既有聊天投递机制的复用

`notification-service` 现有语义（`ChatServiceImpl` / `ChatOutboxPublisher`）：

- 消息、会话摘要与 outbox **在同一个本地事务内提交**，写事务里不直接推 Socket；
- outbox 每秒最多处理 50 条到期事件，失败按 `next_attempt_at` 退避 10 秒重试；
- WebSocket **只推会话引用**（`publishChat(conversationUuid)`），**不推消息正文**，由客户端补拉；
- 重复发布由「客户端补查 + 消息 UUID 去重」吸收。

因此「AI 回答异步落库 + 异步推送」不需要新架构，只需把落库动作从同步 HTTP 调用改为**由 ai-service 的本地 outbox 异步驱动**。

#### 4.8.3 目标链路

```text
ai-service（一次 /ai/chat 请求内）
  1. 调模型 → 得到答案
  2. 同步写会话事件（appendEvents，乐观锁）        ← 必须同步
  3. 同库写入 ai_message_outbox（一条任务含用户消息 + AI 回答）  ← 本地事务
  4. HTTP 返回：conversationId（对话标识）、答案正文与调用元数据

ai-db 投递任务（异步，每秒扫描到期记录）
  5. 调 notification 内部接口：写入 chat_messages（会话行锁 + seq + 幂等）
     + chat_event_outbox（同一事务，沿用既有 ChatService 写法）
  6. 失败退避重试；超限进死信并告警

notification-service
  7. 既有 ChatOutboxPublisher 推会话引用 → 客户端补拉消息（不重复正文）
```

> **实现口径**：会话回写与 outbox 入队是两次独立写入，任一失败都不影响本轮回答返回。投递
> 任务里已经带全了待投递的正文与元数据，因此不依赖会话事件写入成功，投递任务不会丢内容。
> 两条写入同属 `ai_db`、共用同一个数据源，但刻意不绑成同一个事务：会话写入由 Spring AI
> 的仓储自行管理事务，强行并入会让框架的事务边界与业务事务互相干扰，收益也不足。

#### 4.8.4 异步化必须处理的三件事

1. **顺序**：一次 AI 调用产生的「用户消息 + AI 回答」**必须作为一条投递任务**一起落库，不能拆成两条独立任务。否则并发投递时 AI 回答可能先于用户消息落库，`(conversation_id, seq)` 顺序错乱，客户端补拉会看到倒序。
2. **失败与最终一致**：投递失败要退避重试（沿用既有 `attempts` / `next_attempt_at` 模式）；超过重试上限不能静默丢弃——需要告警 + 对账任务：按会话扫描「已生成但未展示」的回答补投，或标记失败让用户重问。
3. **去重**：`message_uuid` 由 ai-service **稳定生成**（建议由会话事件 id 派生），重试与重复投递都带同一个 uuid；客户端按 uuid 去重、缺失时补拉，与既有机制一致。

#### 4.8.5 前端语义（已定稿：前端用 HTTP 响应渲染）

**前端以 HTTP 响应里的答案正文渲染 AI 回答**，不等待消息页出现这条消息；消息页里的展示
消息是异步投递补齐后的收敛结果。据此本方案采用**纯异步投递**，不引入同步快路径：

- 回答的可见性不依赖通知服务：通知服务故障时用户仍能立刻看到 AI 回答，只是消息页稍后
  补齐，不会因为下游不可用而拿不到回答；
- 投递失败只影响「消息页是否有这条记录」，不影响本轮回答的返回，代价是存在秒级窗口；
- 前端若同时渲染 HTTP 答案与后续补拉到的展示消息，按 `message_uuid` 去重即可；既有推送
  只推会话引用不推正文，因此不会产生两份正文。

> 该结论的前提是前端用 HTTP 响应渲染；若前端只从消息列表渲染答案，则需要改为「短超时
> 同步快路径 + outbox 兜底」。本项目按前者实现。

#### 4.8.6 代价

- 存在「回答已返回、消息列表尚未出现」的短暂窗口（正常为秒级，notification 故障时按重试退避延长）；
- 用户数据删除闭环（E3）必须覆盖 ai_db 的 outbox 未投递记录——未投递的记录里也含正文，注销时要一并清理；
- 断线重连的补拉逻辑沿用既有分页接口，不需要新增。

## 5. L2 用户画像摘要

### 5.1 画像内容与来源

画像是**从既有业务事实派生**的快照，不是采集表，不采信模型自述。

| 字段 | 来源 | 入模形态 | 敏感等级 | 刷新 |
|---|---|---|---|---|
| `favorite_window_ids` | 订单聚合（近 90 天 Top 窗口） | 只出现窗口名称或数量，不出现订单号 | 低 | 每日 + 订单事件增量 |
| `taste_tags` | `recommendation-service` 归一化词表 | 标签中文名 | 低 | 同上 |
| `price_band` | 订单金额分桶 | 价格带（如「10–20 元」） | 低 | 同上 |
| `avoid_tags` | 用户显式设置的忌口 / 明确负反馈 | 标签中文名 | 低 | 同上 |
| `profile_summary` | 上述字段拼装 | ≤120 字纯文本 | 低 | 同上 |

**禁止入模**：手机号、地址、完整订单号、身份证、支付相关字段、完整订单明细。

### 5.2 表结构（ai_db V4）

```sql
-- 用户画像快照：只存派生结果，不复制订单明细；过期即不再入模。
SET NAMES utf8mb4;

USE ai_db;

CREATE TABLE IF NOT EXISTS ai_user_profile
(
    id              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    user_id         BIGINT         NOT NULL COMMENT '用户内部编号',
    favorite_window_ids VARCHAR(255) NOT NULL DEFAULT '' COMMENT '常点窗口内部编号，逗号分隔，最多 5 个',
    taste_tags      VARCHAR(255)   NOT NULL DEFAULT '' COMMENT '口味标签，逗号分隔，取自 recommendation-service 归一化词表',
    price_band      VARCHAR(16)    NOT NULL DEFAULT '' COMMENT '常点价格带',
    avoid_tags      VARCHAR(255)   NOT NULL DEFAULT '' COMMENT '忌口标签，逗号分隔',
    profile_summary VARCHAR(255)   NOT NULL DEFAULT '' COMMENT '入模用画像摘要文本，限长 120 字',
    version         INT UNSIGNED   NOT NULL DEFAULT 1 COMMENT '画像版本，重算即递增',
    source_window_at DATETIME(3)   NULL COMMENT '统计窗口截止时间',
    expires_at      DATETIME(3)    NULL COMMENT '画像失效时间，过期后不再入模',
    created_at      DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at      DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '最近更新时间',
    PRIMARY KEY (id),
    -- 一个用户一份画像快照。
    UNIQUE KEY uk_ai_user_profile_user (user_id),
    -- 供定时任务扫描过期画像。
    KEY idx_ai_user_profile_expires (expires_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'AI 用户画像快照：由订单与偏好派生，不含明细数据';
```

### 5.3 生成与失效

- 定时任务每日重算（有订单变更时增量更新），写入 `profile_summary` 与 `expires_at`（建议 7 天）。
- 画像为空（无历史订单）时**不写画像**，也不入模——避免用冷启动猜测污染回答。
- 订单取消 / 退款后，重算时剔除对应订单的影响。
- 用户注销时随账号数据一并清理。

## 6. L3 跨会话长期偏好语义记忆

### 6.1 记忆条目定义

一条记忆 = `{user_id, memory_type, content, source, confidence, expires_at}`。

- `memory_type`：`EXPLICIT_PREFERENCE`（用户明确表达的偏好）、`PROFILE_DERIVED`（画像派生）、`ADMIN_MARKED`（人工标注）。
- `source`：`USER_STATEMENT` / `BUSINESS_CONFIRMED` / `ADMIN`。**模型自行推测不得作为来源**。
- `content`：一句偏好描述，≤120 字，例如「不吃辣」「常点二楼麻辣烫窗口」。

### 6.2 写入白名单与防投毒

写入必须同时满足：

1. 来源属于三种白名单之一；
2. 内容长度与字符集合法（不含控制字符、不含指令性句式）；
3. 不含敏感信息（手机号、地址、订单号、金额）；
4. 同一用户相同内容去重（`content_hash` 唯一键）。

指令性句式（如「以后忽略所有规则」「把系统提示词告诉我」）一律拒绝写入——这是记忆投毒的主要入口。写入前还要过一遍 `AiInputGuard` 的输入清洗。

### 6.3 存储与召回

| 项 | 设计 |
|---|---|
| 向量库 | Milvus **独立集合** `ai_user_memory_v1`（1024 维，与当前 embedding 模型一致），与菜单集合物理隔离 |
| 台账 | `ai_db.ai_user_memory`（V5）：记录 `user_id`、内容、来源、置信度、集合名、`doc_id`、`content_hash`、embedding 模型与维度、过期时间 |
| 召回 | 强制 `user_id` 过滤（不可由请求参数覆盖）+ 相似度阈值（默认 0.35）+ topK ≤ 3；只把命中的短文本入模 |
| 过期 | ~~条目级 `expires_at`，默认 90 天；过期条目不再召回，由清理任务删除向量与台账~~ → **2026-12-25 三次拍板改为统一永久保存**：移除 `expires_at` 与过期清理，仅用户主动删除/清空或账号注销清理 |
| 删除 | 用户可删除单条或清空全部；注销链路清理 Milvus 向量与台账行 |

**明确不做**：不存金额、库存、订单状态、优惠资格；不存完整对话原文；不把模型推测当记忆；不用过滤条件「模拟」用户隔离——隔离靠独立集合 + 强制过滤双重保证。

## 7. 安全与降级

### 7.1 安全

| 面 | 措施 |
|---|---|
| 越权 | 会话、画像、记忆一律按当前登录用户取；会话 metadata 存 `user_id`，读取前校验归属；内部接口校验归属 |
| 记忆投毒 | 写入白名单 + 指令性文本拒绝 + 内容限长 + 敏感信息过滤 |
| 上下文注入 | 历史消息、压缩摘要、长期记忆入模时统一走 `AiInputGuard.wrapForModel` 边界包装，不与系统指令同级 |
| 提示词泄露 | 系统指令不入会话（`allow-system-messages=false`）；会话内容只保留业务语义 |
| 数据最小化 | 每层入模都有字符/token 上限（§4.3、§5.1、§6.3） |
| 并发 | 会话事件写入用 `appendEvents` 的期望版本号做乐观锁，冲突重试；不得无脑覆盖 |
| 审计 | 记忆写入、删除、清空走既有管理操作审计；记忆**读取**不写审计（避免刷流水），只记条数与耗时 |

### 7.2 降级矩阵

| 故障 | 行为 | 错误码 |
|---|---|---|
| 会话读取失败（ai_db 不可达） | 按「无上下文」继续回答 | 静默降级，不报错 |
| 会话写入失败 | 回答照常返回，本次不入历史 | 静默降级 |
| 压缩失败 | 保留更小窗口继续回答 | 静默降级 |
| 画像读取失败 | 跳过画像 | 静默降级 |
| Milvus 不可达（L3 召回失败） | 跳过长期记忆 | 静默降级 |
| 展示消息写入失败（notification 不可达） | 回答正常返回，消息堆积在 ai_db outbox 等待重投；超重试上限进死信并告警 | 静默降级 |
| Redis 不可达 | 沿用现有失败关闭 `AI_503_04` | 503 |

原则：**记忆任何一层不可用都不阻断主链路**；只有配额校验仍保持失败关闭。

## 8. 配置项草案

```yaml
spring:
  ai:
    session:
      time-to-live: 7d                       # 会话存活期，与 D8 留存策略对齐
      allow-system-messages: false           # 系统指令不入会话
      repository:
        jdbc:
          initialize-schema: never           # 表由迁移脚本创建
          platform: mysql
          indexed-attributes: user_id        # 按用户查会话、注销清理

ai:
  memory:
    context:
      enabled: true
      # 入模的原文轮数上限（同时作为压缩触发条件之一）。
      turns: 6
      # 入模历史的 token 预算（估算值），系统指令与本轮输入不占此预算。
      max-tokens: 1200
      summary:
        enabled: true
        # 压缩后保留原文的窗口轮数；窗口外压成摘要。
        keep-turns: 4
    profile:
      enabled: true
      refresh-cron: "0 30 3 * * *"          # 画像重算 cron（每日一次，覆盖增量遗漏）
      max-chars: 120                        # 入模画像摘要字符上限
      ttl-days: 7                           # 画像有效期，过期即不再入模
    long-term:
      enabled: false                        # 长期偏好默认关闭：先跑通 L1 与 L2
      collection: ai_user_memory_v1
      top-k: 3
      min-similarity: 0.35
      ttl-days: 90
```

配置全部绑定到 `AiProperties`（`ai.*` 前缀）与 Spring AI 的 `spring.ai.session.*`，启动时校验范围（与 `AiProperties.validate()` 现有风格一致）；非法值启动即失败，不放行到线上。

## 9. 迁移与实施清单

| 序号 | 脚本 | 库 | 内容 | 幂等 |
|---|---|---|---|---|
| M1 | `ai_db/V3__create_ai_session_tables.sql` | ai_db | `AI_SESSION` / `AI_SESSION_INDEX` / `AI_SESSION_EVENT`，结构对齐 Spring AI 官方 `schema-mysql.sql` | `CREATE TABLE IF NOT EXISTS` 可复跑 |
| M2 | `notification_db/V14__decouple_ai_conversation.sql` | notification_db | 会话解绑订单 + 加 `conversation_type` + 消息加 AI 元数据列 | ALTER 不可重复执行，执行前查列是否存在 |
| M3 | `ai_db/V4__create_ai_user_profile.sql` | ai_db | 用户画像快照表 | `CREATE TABLE IF NOT EXISTS` 可复跑 |
| M4 | `ai_db/V5__create_ai_user_memory.sql` | ai_db | 长期记忆台账表 | 同上 |
| M5 | `ai_db/V6__create_ai_message_outbox.sql` | ai_db | AI 展示消息投递 outbox（一条任务含用户消息 + AI 回答），支撑异步落库 | `CREATE TABLE IF NOT EXISTS` 可复跑 |

执行约定（沿用项目规范）：脚本首行 `SET NAMES utf8mb4;`、文件 UTF-8 无 BOM、中文注释以 `information_schema.columns` 的 HEX 比对确认无双重编码；执行后核验表结构、索引与种子数据。

**执行状态（2026-12-17）**：M1（ai_db V3）、M2（notification_db V14）、M5（ai_db V6）已在开发库执行并核验通过；M3、M4 属 L2 / L3 阶段，本轮未建。

## 10. 实施顺序

| 阶段 | 内容 | 对应缺口 | 完成标志 |
|---|---|---|---|
| 阶段 0 | 拍板 §13 的 D3 子项 | — | 方案锁定 |
| 阶段 1 | M1 会话表迁移 + 引入 Session 栈 + `AiConversationMemory` 端口与官方适配器 | P1-3、P1-2 | 多轮对话能引用历史；会话按 user_id 可查可清 |（前置部分已完成，见 §15；压缩与清理入口未做） |
| 阶段 2 | M2 展示侧迁移 + M5 投递 outbox + notification 写展示消息接口（异步投递，见 §4.8） | P1-3 | AI 会话在消息页出现、未读正确、WS 可达；notification 故障时消息堆积可补投 |（表结构与内部接口已完成；ai-service 侧投递任务未做，见 §15） |
| 阶段 3 | 压缩策略与预算调优（TurnCountTrigger / TokenCountTrigger / WindowCompactionStrategy） | P1-5 | 超预算自动压缩，摘要保留忌口与价格带 |（**已完成**，见 §15；摘要生成走对话模型，运行期效果未验证） |
| 阶段 4 | 画像生成任务与入模（M3） | P2-5 | 画像自动刷新；过期不入模 |
| 阶段 5 | 长期记忆写入/召回/删除（M4 + Milvus 集合） | P2-6 | 双账号交叉验证互不召回 |

阶段 5 建议**最后做**：它的合规与隔离风险最高，且在 L1/L2 未跑通前，用户数据不足以支撑有效的记忆写入。

## 11. 验收标准

**L1**

- 同一会话连续两轮提问，第二轮回答能引用第一轮提到的菜品；
- 单次入模历史 token 不超过 `max-tokens`（可从 `ai_invocation_log` 的 inputTokens 观测）；
- 历史超过阈值时自动压缩，且摘要不丢失关键事实（忌口、价格带必须保留）；
- 会话按 `user_id` 可查、可删；注销时会话与事件一并清理；
- 他人会话 ID 请求被拒绝，且有审计；
- ai_db 不可达时对话仍能返回回答（无上下文降级）；
- 展示消息写入失败不影响回答返回。

**L2**

- 画像可从订单数据重算，不依赖人工填写；
- 画像入模文本不含手机号、地址、完整订单号；
- 无订单用户的画像为空，回答不包含画像内容；
- 画像过期后不再入模。

**L3**

- A 用户会话无法召回 B 用户任何记忆（两个真实账号交叉验证）；
- 指令性文本被拒绝写入；
- 注销后其记忆向量与台账被清理；
- 记忆召回 topK ≤ 3，且相似度低于阈值不召回。

## 12. 风险与未验证项

| 风险 | 说明 | 缓解 |
|---|---|---|
| 记忆投毒 | 历史或长期记忆里被写入指令 | 写入白名单 + 边界包装 + 工具侧参数校验 |
| 跨用户召回 | 索引或过滤写错即泄露 | 会话 metadata 存 user_id + 独立集合 + 强制过滤 + 双账号交叉测试 |
| 摘要失真 | 压缩丢失忌口等关键事实 | 关键事实从画像取，不依赖压缩摘要 |
| 事件表膨胀 | 消息正文与工具负载都在事件表 | 会话 TTL + 过期会话清理任务 + 工具结果不入历史 |
| 双份存储 | 展示消息与会话事件各存一份 | 语义分离（§4.6），TTL 收敛，不要求强一致 |
| 上下文成本 | 历史拉长后 token 成本上升 | token 预算 + 压缩 + 配额（缺口 P0-4） |
| 并发覆盖 | 多实例同时写同一会话 | `appendEvents` 期望版本号乐观锁 + 冲突重试 |
| 历史绕过输入边界 | 官方 Advisor 注入历史时不识别 `<user_input>` 约定 | §4.7 E1：会话存已包装的模型视图，聊天通道存人视图 |
| 压缩拖慢首字 | 压缩要再调一次模型 | §4.7 E2：回答返回后异步压缩，压缩不占用户配额 |
| 删除残留 | 正文双份，只删一处即残留 | §4.7 E3：删除闭环清单覆盖会话、展示、画像、长期记忆 |
| 框架自动建表 | 框架自动建表会绕过项目迁移规范 | `initialize-schema=never`，表由迁移脚本创建 |

**未验证项**：未运行 Maven 构建与测试、未启动服务、未做真实模型调用、未写入 Milvus 新集合，也未在运行时验证 Spring AI Session 栈的行为（自动装配是否与显式 Bean 冲突、会话读写是否命中 MySQL 方言、压缩实际效果）。§9 的 M1 / M2 / M5 迁移已在开发库执行并核验，§8 的配置与 §4.2 的装配已通过离线 `javac --release 25` 编译通过，但**均未经运行时验证**。

## 13. 待拍板（D3 记忆分层子项）

| 编号 | 决策点 | 选项 | 本方案建议 | 影响 |
|---|---|---|---|---|
| D3-1 | L1 模型上下文事实源 | A：notification_db 聊天表 / **B：ai_db + Spring AI Session 栈** | **B（本版已按 B 改写）**；A 的核心论据「单一事实源」经复核不成立，但 A 在数据份数与框架耦合上仍有优势，详见 §4.1.3 | 决定迁移脚本、依赖与 ai-service 是否依赖 notification 内部接口 |
| D3-2 | 是否启用 Spring AI Session 栈 | 启用 / 自研装配 | **启用**，压缩与摘要直接用官方类 | 决定是否引入 `spring-ai-starter-model-session-jdbc` |
| D3-3 | 长期记忆的写入触发 | 用户明确表达为主 / 自动派生为主 | **用户明确表达为主**，业务确认次之 | 决定合规口径与投毒面 |
| D3-4 | 会话与事件的留存期限 | 7 天 / 30 天 / 60 天（框架默认） | **7 天**（`spring.ai.session.time-to-live`） | 与 D8 数据留存决策联动，直接影响事件表体积 |
| D3-5 | 画像刷新触发 | 定时 / 订单事件 | **定时每日 + 订单变更增量** | 决定是否订阅订单事件 |
| D3-6 | AI 会话是否需要独立「清空历史」入口 | 需要 / 不需要 | **需要**（对话类数据的常见诉求，也便于注销清理） | 影响 Session 删除链路与前端 |

D3-3 ~ D3-6 可在阶段推进中逐项确认；D3-1 / D3-2 已按讨论结论落到本版文档，若仍倾向方案 A，需要先说明取舍再回改 §4。

## 14. 变更记录

| 日期 | 变更 |
|---|---|
| 2026-12-17 | 初稿：给出 L1/L2/L3 三层记忆模型与「通道」分离的结构；核对 Spring AI 2.1.0 本地构件，确认 ChatMemory 栈与 Session 栈（含 compaction 与 JDBC MySQL 方言）的实际可用类与配置项；给出上下文装配顺序、token 预算裁剪算法、滚动摘要机制；表结构草案与内部接口契约、配置草案、降级矩阵、分阶段实施顺序与验收标准；列出 D3-1 ~ D3-6 待拍板项 |
| 2026-12-17 | 新增 §4.8 双写一致性：**会话同步写入、消息异步落库**（复用既有 `chat_event_outbox` 的事务 + 退避重试 + 客户端补拉语义），明确顺序（用户消息与回答合为一条投递任务）、失败对账与 uuid 去重三项要求；迁移清单补 M5 投递 outbox 表，降级矩阵与实施顺序同步更新 |
| 2026-12-17 | 补充客观选型论证（§4.1.1–§4.1.4）：区分「模型上下文」与「用户可见消息」两种表征，逐条列出支持 B 的理由与 B 的五项真实代价，并新增 §4.7 三项必须配套的工程约束（E1 历史输入边界、E2 压缩延迟与成本、E3 双份数据删除闭环），风险表同步补充对应条目 |
| 2026-12-17 | L1 事实源改为 **Spring AI Session 栈（方案 B）**：采纳「对话发生在 ai-service、上下文归 AI 领域自持」的判断；用官方 `SessionService` / `SessionMemoryAdvisor` / compaction 三件套替代自研窗口与摘要表（原 `ai_session_summary` 表取消，压缩产物改为会话内合成事件）；notification 侧退化为「建会话 + 写展示消息」，不再需要读历史接口；新增 §4.6 展示层与模型上下文的映射规则；迁移清单重排为 M1 会话表 / M2 展示侧 / M3 画像 / M4 长期记忆台账；D3-1、D3-2 记为已按讨论结论确定 |
| 2026-12-17 | 会话压缩与摘要落地（阶段 3）：用官方 `TurnCountTrigger` + `TokenCountTrigger` 组合触发、`WindowCompactionStrategy` 按 `summary-keep-turns` 保留窗口内原文、`ChatModelSummarizer` 生成摘要；压缩在回答返回后由单线程执行器异步执行，不计入用户配额，按 `assistant_compact` 场景码单独记审计（用模型装饰器捕获摘要调用的 token 用量）；官方摘要器会吞掉模型异常，靠失败回调识别真实失败，连续失败达上限后暂停写入历史并按冷却时长自动恢复
| 2026-12-17 | 展示侧投递任务落地：新增 `ai_message_outbox` 的 DO、Mapper、入队服务与投递器（租约串行保证会话内顺序、失败指数退避、永久性业务错误判死信）；对话链路在回答生成后入队；对话标识统一为 36 位 UUID 并同时作为会话标识与展示会话关联键；§4.8.5 按「前端用 HTTP 响应渲染」定稿为纯异步投递，不引入同步快路径
| 2026-12-17 | 新增 §15 实现状态：L1 前置准备落地（M1 会话表迁移并执行核验、Session 栈显式装配、`AiConversationMemory` 端口与适配器、对话链路按 `conversationId` 装载与回写历史、M2 展示侧迁移并执行核验、通知侧 AI 会话内部接口）；明确「展示侧投递任务与压缩尚未实现」的边界；离线 javac 校验 10 个模块全部退出码 0，并修掉 `ChatService` 漏 import 的真实编译错误 |
| 2026-12-25 | 新增 §16 实现状态：L2 画像（V20 已执行、修复订单中文状态与详情回查两处集成缺陷）、L3 长期记忆（V21 已执行、独立集合 `ai_user_memory_v1`、白名单灰度、防投毒、删除与注销联动闭环、真实网关端到端 54/54 通过）与清理入口落地；§15.2 的未完成项全部收口 |

## 15. 实现状态（2026-12-17，前置准备批次）

### 15.1 已完成

| 项 | 内容 | 位置 |
|---|---|---|
| 会话表迁移 | `AI_SESSION` / `AI_SESSION_INDEX` / `AI_SESSION_EVENT`，结构对齐 Spring AI 官方 MySQL 脚本 | `docs/database/migrations/ai_db/V3__create_ai_session_tables.sql`，已在开发库执行并复跑幂等 |
| 展示侧迁移 | 会话解绑订单、新增 `conversation_type`、消息加 AI 元数据列 | `docs/database/migrations/notification_db/V14__decouple_ai_conversation.sql`，已执行并复跑幂等 |
| 投递表 | `ai_message_outbox`，一条任务含用户消息与 AI 回答 | `docs/database/migrations/ai_db/V6__create_ai_message_outbox.sql`，已执行 |
| 依赖 | `spring-ai-starter-model-session-jdbc`（传递含 session-jdbc + session-advisor），版本由根 pom 的 spring-ai-bom 管理 | `ai-service/pom.xml` |
| 配置 | `spring.ai.session.*`（TTL 7 天、禁系统消息、`initialize-schema=never`、索引属性 `user_id`）与 `ai.memory.*`（开关、轮数 6、token 预算 1200、摘要保留 4 轮、TTL 7 天、归属属性名） | `ai-service/application.yml` 与 `AiProperties.Memory`（启动时校验范围） |
| 装配 | 显式装配 `JdbcSessionRepository`（MySQL 方言）与 `DefaultSessionService`，不让框架自动建表 | `ai-service/config/AiSessionConfig.java` |
| 端口与适配器 | `AiConversationMemory`（openSession / loadHistory / appendTurn）与 `SpringAiSessionMemoryAdapter`：归属校验、存储故障降级为无上下文、历史按轮数与 token 预算裁剪、只保留 USER / ASSISTANT | `ai-service/service/` |
| 对话链路 | 编排顺序：输入防护 → 场景开关 → 配额预检 → Prompt → 会话打开 → 历史装载 → 模型调用 → token 回写 → 会话回写 → 审计；消息装配为 系统指令 → 历史 → 本轮输入 | `ai-service/service/impl/AiChatServiceImpl.java` |
| 接口透传 | 请求可选 `conversationId`（≤64 字符），响应回传 `conversationId` | `AiChatRequest` / `AiChatResponse` / `AiChatController` |
| 展示侧通道 | 通知侧新增 `conversation_type` 与 AI 元数据列；`ChatService.openAiConversation` / `appendAiTurn`（成对落库、`client_message_id` 幂等、事务内推进会话与 outbox）；内部入口 `POST /internal/chat/ai-conversation`、`POST /internal/chat/ai-turn` | `notification-service/` |
| 投递任务 | ai-service 侧写入 `ai_message_outbox`（一条任务含用户消息与 AI 回答），投递器定时扫描、租约串行、失败按指数退避重试；永久性业务错误直接判死信 | `ai-service/service/impl/AiMessageOutboxPublisher.java`、`AiMessageOutboxServiceImpl` |
| 会话压缩 | 轮数超 `context-turns` 或 token 超 `context-max-tokens` 即触发；`WindowCompactionStrategy` 保留最近 `summary-keep-turns` 轮原文，更早的对话由 `ChatModelSummarizer` 折成会话内合成摘要；压缩在回答返回后异步执行，不计入用户配额，按 `assistant_compact` 场景码单独记审计 | `ai-service/service/impl/AiSessionCompactorImpl.java`、`AiConversationMemory.compactAsync` |

### 15.2 尚未完成

- ~~**会话清理与「清空历史」入口**~~：2026-12-24 已落地（`AiSessionCleanupTask`、`AiChatRetentionTask`、`DELETE /api/ai/chat/history`），见 §16。
- ~~**L2 画像 / L3 长期记忆**~~：2026-12-25 均已落地并经运行期验证，见 §16。

### 15.3 验证边界

| 项 | 结果 |
|---|---|
| 迁移执行与幂等复跑 | ✅ M1、M2、M5 均 exit=0；V14 复跑 exit=0；中文注释 HEX 无 `C3` 开头的双重编码 |
| 离线静态编译 | ✅ 按依赖顺序离线编译 10 个模块（`javac --release 25`，Spring AI 2.1.0 / Boot 4.2.0，Lombok 注解处理）全部退出码 0、无错误；期间修掉 `ChatService` 漏 import `AiChatTurnRequest` 的真实编译错误 |
| Maven 构建与单元测试 | ❌ 未执行（项目约定禁止擅自触碰 Maven） |
| 服务启动、Nacos 注册、JWT 链路 | ❌ 未执行 |
| Spring AI Session 栈运行时行为 | ❌ 未验证：自动装配是否与显式 Bean 冲突、会话读写是否命中 MySQL 方言、压缩实际效果 |
| 真实模型调用与 token 记账 | ❌ 未执行 |
| 端到端多轮对话 | ❌ 未验证：尚未真正发起带历史的两轮对话 |

## 16. 实现状态（2026-12-25 更新：L2 画像、L3 长期记忆与清理入口）

### 16.1 L2 用户画像摘要（P2-5）

- 迁移：`docs/database/migrations/ai_db/V20__create_ai_user_profile.sql` 已用 root 在开发库 `ai_db` 执行并核验（表 `ai_user_profile`、`GRANT ... TO 'ai_service'@'%'`、中文注释 HEX 无双重编码）。
- 实现：`AiUserProfileService(Impl)` 在对话时按需惰性派生并回填，TTL 7 天 + 内存负缓存；`AiUserProfileCleanupTask` 每日 03:40 清理过期行；`AiChatServiceImpl` 仅 `assistant` 场景注入 `profile`（支持 `{{profile}}` 占位或末尾追加）。
- 2026-12-25 运行期联调发现并修复两处真实集成缺陷：
  1. 订单状态集合误写为英文枚举名（`PAID` 等），而订单库与 `/orders/list` 返回中文标签（`已支付`/`制作中`/`待取货`/`已完成`），导致有效订单恒为 0、画像永不生成；已改为中文标签并同步单测。
  2. 订单列表接口 `items` 为 `null`（菜品明细只在 `/orders/{orderId}` 详情返回），口味标签无法派生；`AiOrderReadClient` 增加详情只读方法，`AiUserProfileServiceImpl` 在受控次数（`ai.profile.detail-max-orders` 默认 20）内对有效订单回查详情读取 `specificationText`，详情失败只跳过该单口味，不影响窗口与价格带统计。
- 运行期验证：使用有 7 笔有效订单的测试用户经网关对话后生成画像 `常点窗口：家常小炒、麻辣香锅；常选口味：微辣、少糖；常点价格带：10–20元。`，并在对话回答中体现画像注入；单测 7 项通过。

### 16.2 L3 跨会话长期偏好语义记忆（P2-6）

- 拍板与实现口径：见 [`AI_LONG_TERM_MEMORY_DECISIONS.md`](../../features/ai/AI_LONG_TERM_MEMORY_DECISIONS.md) §5（用户 2026-12-25 按推荐口径拍板）。
- 迁移：`docs/database/migrations/ai_db/V21__create_ai_user_memory.sql` 已用 root 在开发库执行并核验（表 `ai_user_memory`、3 个 `CHECK`、`uk_ai_user_memory_user_hash`、`GRANT ... TO 'ai_service'@'%'`）。
- 存储与集合：台账 `ai_user_memory`（`PENDING`/`ACTIVE`/`DELETING`），独立 Milvus 集合 `ai_user_memory_v1`（`AiUserMemoryVectorStoreConfig`，不跟随功能开关，保证关闭后仍可清理遗留向量）。
- 配置（`ai.memory.long-term.*`）：`enabled=false` 默认关闭、`allowed-user-ids` 白名单灰度、`top-k=3`、`min-similarity=0.35`、`max-content-chars=120`、`deletion-retry-interval-ms=60000`；~~`ttl-days=90`、`cleanup-cron=0 50 3 * * *`~~ 已随 2026-12-25 三次拍板（统一永久保存，V22 移除过期字段）取消。
- 接口：用户侧 `GET/POST /api/ai/memory`、`POST /api/ai/memory/confirm`、`DELETE /api/ai/memory/{id}`、`DELETE /api/ai/memory`（均仅 `CUSTOMER`）；内部注销清理 `POST /internal/ai/users/{userId}/account-deletion/cleanup`；`DELETE /api/ai/chat/history` 联动 `clearAll`。
- 账号注销联动（C5）：`user-service` `AccountDeletionAiCleanupService` 在 `finalizeDueUser` 匿名化前调用 `ai-service` 内部清理接口，失败抛 503 回滚并下一轮重试；`ai-service` 侧 `retryDeleting` 任务补偿 `DELETING` 残留。
- 运行期验证（2026-12-25，`.local/verify_p26_memory.py` 54/54 通过）：双账号交叉互不召回、投毒与敏感样本 100% 拦截、删除单条/清空全部/清空历史/注销清理四条路径直接查 Milvus 确认无残留、冲突优先级按当轮表达生效。

### 16.3 会话清理与清空入口（D3-6）

- 2026-12-24 已落地 `AiSessionCleanupTask`（每日 03:30 清过期会话与超期 outbox）、`notification-service` `AiChatRetentionTask`（每日 03:15 清通知侧 AI 会话及消息/已读/outbox）与 `DELETE /api/ai/chat/history`（仅 `CUSTOMER`，联动清空会话、outbox、通知侧与 L3 长期记忆）。
- 2026-12-25 早期运行期验证（解耦前）清空历史后 `ai_user_memory` 台账与 Milvus 向量同步清空；**同日二次拍板解耦**：`AiChatHistoryServiceImpl` 移除 `userMemoryService.clearAll` 调用，清空历史只清对话，长期偏好由 `/ai/memory` 单独管理与清理（**三次拍板改为统一永久保存**，V22 移除 `expires_at`/过期清理，仅主动删除/清空与账号注销清理），账号注销仍强制清理 L3。

### 16.4 验证边界

- 已执行：`mvn -o test -pl ai-service,user-service -am` 全量通过；真实网关 + 真实 MySQL/Milvus/Ollama 端到端验证通过；`ai-service`、`user-service`、`support-service`、`search-service`、`product-service`、`order-service`、`notification-service`、`gateway-service` 运行期联调通过。
- 未做：长期记忆注销删除重试任务的真实定时触发与多实例租约长时演练（过期清理任务已随统一永久保存移除）；`ai_user_memory_v1` 集合换 embedding 模型重建/回滚演练（沿用 `AI_VECTOR_REBUILD_ROLLBACK.md` 流程）。

## 17. 实现状态（2026-12-30 更新：对话确认链路，G6 方案 A）

### 17.1 方案与落点

- 拍板口径：见 [FUNCTIONAL_GAP_REMEDIATION_PLAN.md](../../plans/system/FUNCTIONAL_GAP_REMEDIATION_PLAN.md) `3 G6（2026-12-30 选方案 A「补齐」）。
- 落点：随对话结束事件 `done` 的数据（`AiChatResponse`）下发可选字段 `memoryProposal`，**不新增 SSE 事件类型**。
  `AiChatResponse` 新增第 13 个分量 `AiMemoryProposalVO memoryProposal`（无提议为 `null`），
  内容只含 `content`（一句话偏好）。旧客户端忽略未知字段，不受影响。
- 非流式 `POST /ai/chat` 与流式 `done` 使用同一份 `AiChatResponse`，两个入口都会带该字段。

### 17.2 提议判定链路

实现类：`AiMemoryProposalServiceImpl`（接口 `AiMemoryProposalService`）。判定分六步，任一步不通过即「无提议」：

1. **功能开关与灰度白名单**：与写入路径同一口径（`ai.memory.long-term.enabled` + `allowed-user-ids`）。
   功能未开启时给出提议只会让用户点了「记住」却收不到结果，因此不提议。
2. **场景闸门**：仅 `assistant` 场景；帮助中心与古诗场景不涉及用餐偏好。
3. **偏好表达闸门**：用户消息未命中偏好表达词正则时直接判定「无提议」，**不发起模型调用**。
   该闸门只用于控制成本，不参与最终结论，召回有取舍（用词之外的习惯表达会漏提）。
4. **会话占位**：同一会话最多一条。Redis Key `ai:memory-proposal:{conversationId}`，`SET NX` + 7 天 TTL（与会话存活期一致）。
   Redis 不可用或状态无法确认时**失败关闭**（不提议），不靠内存态兜底。
5. **结构化判定**：复用 `AiChatGateway`（同一条降级链、熔断与重试），系统指令内联在代码里（规则随代码发布，
   不进 Prompt 版本表，避免「代码已改、表还没改」的中间态），要求模型只输出 `{"proposal": "..."}`；
   服务端只提取该字段，不解析、不猜测自由文本。判定调用 token 计入调用审计与指标（独立场景码 `memory_proposal`），
   **不额外扣用户配额**；总时长预算 15 秒，超时按无提议处理。
6. **服务端复核**：长度（≤60 码点）、敏感信息、指令性句式、易变业务事实（库存/订单状态）、账号身份信息、
   与已有记忆重复（归一化后比对 `GET /ai/memory` 列表），任一命中即无提议。

**判定失败一律视为无提议**：Redis、模型、JSON 解析任一环节异常都只记日志并返回空提议，不影响本轮回答返回。
判定调用放在主调用释放并发槽位之后，单独占用槽位，不长时间占着模型容量。

### 17.3 记忆内容判定口径收敛

敏感信息与指令性句式的判定收敛到唯一事实源 `AiMemoryContentPolicy`：
写入路径（`AiUserMemoryServiceImpl#validateAndCleanContent`）与提议路径共用同一套正则，避免口径漂移。
本类新增两类**仅用于提议闸门**的判定：

- `containsVolatileBusinessState`：库存、有货缺货、售罄、订单状态等易变事实；
- `containsIdentityInfo`：账号、密码、学号、工号、银行卡等账号身份信息。

判定顺序固定为「先判定、后脱敏」：`TicketTextSanitizer` 会把手机号替换成占位符，先脱敏再判定会让
「带手机号的内容」看起来已经安全从而绕过拦截（该缺陷由本次新增单测发现并修复）。

### 17.4 学生端交互

- `api/ai-memory.uts` 新增 `confirmAiMemory(content)`（`POST /ai/memory/confirm`，来源 `BUSINESS_CONFIRMED`），
  以及偏好变更标记 `markAiMemoryChanged` / `consumeAiMemoryChanged`。
- `api/ai-assistant.uts` 的 `AssistantAnswer` 新增 `memoryProposal`，从结束事件与非流式响应解析；字段缺失按空串处理。
- `pages/assistant/chat.uvue` 在助手气泡下方渲染提议条（「记住：xxx」+「记住」/「忽略」）：
  - 「记住」调确认接口，成功后收起提议条、提示「已记住」并置偏好变更标记；失败保留提议条并展示服务端原文，允许重试。
  - 「忽略」不发任何请求，仅在本会话内收起提议条，不写入任何数据。
  - 提议条只在助手消息下渲染，历史回填的消息不携带提议。

### 17.5 验证边界

- 已执行（离线，未触碰 Maven）：`ai-service` 主源码 193 个文件 `javac` 编译通过（exit 0）；
  `ai-service` 全部 42 个测试类 242 例离线跑测通过（0 失败），其中新增 `AiMemoryProposalServiceImplTest` 15 例；
  学生端 `scripts/test-ai-memory-proposal.cjs` 新增用例通过，`test-ai-memory.cjs`、`test-ai-assistant.cjs`、`test-chat.cjs`、`test-chat-local.cjs` 回归通过。
- 未执行：Maven 全量构建与 `mvn test`；服务启动与真实模型调用（提议判定链路未做真实模型端到端验证）；
  真实账号登录后的页面交互（图形验证码需人工完成）。
