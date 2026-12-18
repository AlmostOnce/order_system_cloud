# Spring AI 接入设计

> 状态：**P0-1 骨架已落地（2026-12-17）**，实现说明与验证边界见 [`ai-service/README.md`](../../../ai-service/README.md)。
> 已新增独立 `ai-service` 与 `ai_db` 基础表、三模型通路、单轮对话、版本化 Prompt、token 配额与调用审计；
> 实际版本基线为 **Boot 4.2.0 + Spring Cloud 2026.0.0 + Spring Cloud Alibaba 2025.1.0.0 + Spring AI 2.1.0 + SAA 2.1.0.1**，
> 升级方案见 [`docs/operations/upgrade/SPRING_BOOT_4_UPGRADE.md`](../../operations/upgrade/SPRING_BOOT_4_UPGRADE.md)。
> 全部候选场景（S1–S18）、优先级建议与明确不建议的用途见 [`AI_SCENARIO_CATALOG.md`](AI_SCENARIO_CATALOG.md)。
> **向量库已选型 Milvus（2026-12-17）**：决定与实施方式见 [`ADR-0001`](../../architecture/decisions/ADR-0001-milvus-vector-store.md)；
> `ai-service` 已引入 `spring-ai-starter-vector-store-milvus` 并完成连接与集合初始化配置（Milvus 2.6.28，1024 维，HNSW + COSINE，集合 `ai_menu_vectors_v2`）。
> **菜单向量链路已落地（2026-12-17；2026-12-18 换官方 embedding 模型并切集合 v2）**：本地 Ollama 官方 `qwen3-embedding:0.6b` + Spring AI `VectorStore`（Milvus）实现菜单商品向量同步与语义检索（`/ai/vectors/menu/sync`、`/ai/vectors/menu/search`），登记表 `ai_vector_document` 支撑幂等差量同步，启动/定时对账同步；混合检索与 RAG 仍未实现。详见 `ai-service/README.md`。
> **记忆方案尚未决定**。工具调用、多轮记忆、流式、RAG 与混合检索均未实现。
> 注：本文 §4 S1-B、§5.3、§5.5.2、§6、§8 等关于使用 ES `dense_vector` / `ElasticsearchVectorStore` 的段落是选型前的历史设计，
> 已被 ADR-0001 取代：**Milvus 负责向量，ES 只保留关键词检索**，不再给菜品索引加向量字段。
> 文中的模型能力、成本与延迟均为工程估算，接入前需用实际模型实测校准。

## 1. 现状与接入前提

### 1.1 项目已有的 AI 相关基础

| 已有能力 | 位置 | 对 AI 接入的价值 |
|---|---|---|
| 结构化商品目录（菜品、分类、窗口、规格、口味标签） | `product-service`、`product_db` | 检索与推荐的唯一事实源，可直接做 RAG 语料 |
| 口味归一化 | `recommendation-service` 的 `SpecificationPreferenceNormalizer` | 查询理解所需的标签体系已存在，不必另造 |
| 搜索索引与别名 | `search-service`、ES 别名 `menu-products-current` | 语义检索的落地端；ES 9.x 可直接承载向量字段 |
| 完整聊天通道 | `notification-service`：会话、消息、已读、未读、撤回、outbox、WebSocket | 智能助手**复用现成通道**，前端聊天 UI 零改造 |
| 推荐特征投影 | `recommendation-service`：购买、收藏、搜索意图、热度 | 推荐理由生成的输入已是结构化特征，无需重算 |
| 评论正文 | `comment-service` + MongoDB | 评论摘要的语料来源 |
| 反馈工单 | `support-service`：类型 DINING/SOFTWARE，状态 PENDING/PROCESSING/CLOSED | 客服分流的落点；AI 不改变状态机 |
| 统计读模型 | `statistics-service`：销量榜、月售、窗口维度 | 经营问答的指标来源 |
| 审计与链路追踪 | `audit-service`、SkyWalking | AI 调用审计与 Trace 可直接复用 |

### 1.2 技术前提与版本决策

Spring AI 2.x 只能运行在 Spring Boot 4.x 上，因此本项目需要一次主干升级。
完整决策过程、迁移清单与执行顺序见
[`docs/operations/upgrade/SPRING_BOOT_4_UPGRADE.md`](../../operations/upgrade/SPRING_BOOT_4_UPGRADE.md)。

实际版本矩阵（2026-12-16 升级完成后的基线，取代早先 4.1.3 计划）：

| 组件 | 目标版本 |
|---|---|
| Spring Boot | 4.2.0 |
| Spring Cloud | 2026.0.0 |
| Spring Cloud Alibaba | 2025.1.0.0（Nacos / Sentinel / Seata） |
| Spring AI | 2.1.0 |
| Spring AI Alibaba | 2.1.0.1 |
| Java | 25（不变） |

模型接入两种形态，**通过配置切换，业务代码不变**（切换架构见 5.5）：

- **本地 Ollama**（开发默认）：零 token 成本、可离线、数据不出内网；质量与并发受本机资源限制。
- **云端千问**（生产可选）：走 DashScope，质量与并发更好，按 token 计费。

SAA 的定位：首选方案下引入 **SAA 2.0.3.0**（对齐 Spring AI 2.0.3 + Boot 4.1.3），使用其
DashScope 原生通路、Agent Framework、Graph 与 Studio 调试能力。但 **SAA 不是接入千问的必要条件**：
DashScope 提供 OpenAI 兼容端点，Spring AI 官方的 OpenAI starter 即可调通，不需要
`DashScopeChatModel`。若 SCA 在 Boot 4.1 上验证失败、回退到 Boot 4.0，则去掉 SAA 改走兼容模式
（见 5.5.4）。

## 2. 设计原则与能力边界

这是本文档最重要的一节。AI 在本项目中是**增强层**，不是判据层。

### 2.1 三条硬边界

1. **AI 不产生业务事实。** 金额、库存、订单状态、优惠资格、退款额度只能来自既有服务与数据库；
   模型输出的数字一律视为不可信文本。
2. **AI 不执行有副作用的写操作。** 不下单、不支付、不退款、不扣库存、不锁券、不处罚、不删内容。
   AI 只能产出「建议 + 结构化参数」，由前端展示、用户确认后调用既有接口执行。
3. **AI 故障不阻断主链路。** 所有 AI 能力必须有确定性降级路径：语义搜索降级为关键词搜索、
   推荐理由降级为不展示、助手降级为提示稍后再试。目录浏览、下单、支付不依赖 AI 服务可用性。

### 2.2 一句话判据

> 该动作失败时，用户能不能接受"这次没有 AI"？能，才允许把 AI 放进去；不能，说明它是判据，不该用 AI 实现。

## 3. 落地场景清单

按「价值 ÷ 风险」排序。P0 为建议首期，P1/P2 依次推进。

| 编号 | 场景 | 落点模块 | 用到的 AI 能力 | 优先级 | 主要风险 |
|---|---|---|---|---|---|
| S1 | 语义搜索与查询理解 | `search-service` | 结构化抽取 + 向量检索 | P0 | 抽取错误导致漏搜，需保留关键词兜底 |
| S2 | 智能点餐助手 | `notification-service` + 新 `ai-service` | 工具调用 + RAG + 多轮对话 | P0 | 越权访问、幻觉菜品、成本失控 |
| S3 | 推荐理由生成 | `recommendation-service` | 结构化特征转自然语言 | P1 | 理由与实际特征不符 |
| S4 | 评论摘要 | `comment-service` | 长文本摘要 | P1 | 摘要失真、差评被弱化 |
| S5 | 商品文案与标签运营 | `product-service` | 生成 + 结构化输出 | P1 | 错误标签污染推荐特征 |
| S6 | 客服工单分流与回复草稿 | `support-service` | 分类 + 摘要 + 相似检索 | P2 | 误分类、草稿误导处理人 |
| S7 | 经营分析问答 | `statistics-service` | 指标目录 + 参数抽取 + 解读 | P2 | 数字幻觉、越权看跨餐厅数据 |
| S8 | 内容审核辅助 | `comment-service`、公告 | 语义违规识别 | P2 | 误判导致误处罚 |
| S9 | 通知/公告文案草稿 | `notification-service` | 生成 | P2 | 低风险，人工确认后发送 |

明确排除：销量预测、库存预测、风控建模——这些是机器学习问题，不是 LLM 擅长的方向；
用 Spring AI 硬做只会得到不可靠结果。

---

## 4. 场景详述

### S1 语义搜索与查询理解（P0）

**问题**：现有 ES 检索基于词项匹配，学生输入「想吃点清淡的、别太辣、十五块以内」时，
关键词命中率低，因为「清淡」「别太辣」「十五块」不在菜名里。

**方案分两期：**

**S1-A 查询理解（首期，低风险）**

```text
学生输入自然语言
  → LLM 结构化抽取（BeanOutputConverter 输出 JSON Schema 校验）
  → 得到 SearchIntent { keywords, maxPrice, minPrice, tasteTags, excludeTasteTags, windowId, categoryId }
  → 服务端二次校验：价格区间夹取到合法范围、标签必须在既有枚举内、windowId 必须存在
  → 拼装既有 ES 查询（不改变索引结构）
  → 无 LLM 时：整句作为 keywords 走原查询
```

- 标签词表来自 `recommendation-service` 已归一化的口味标签（辣度、甜度、温度/冰度、口味组），
  **不接受模型自由发挥的新标签**；不在词表内的标签一律丢弃。
- 结构化结果按 `queryHash` 缓存 24 小时：同一句高频查询只花一次模型成本。
- 抽取失败、超时、模型不可用时，以原句直接走关键词检索——功能退化但不报错。

**S1-B 向量混合检索（二期）**

- ES 已有 8.x，可直接在 `menu-products-*` 索引增加 `dense_vector` 字段，用 kNN 检索，再与 BM25
  结果做 RRF 融合。**不引入第二个向量库**，避免多一个需要运维的组件。
- 向量由 `ai-service` 在商品内容变更事件（既有 outbox 已覆盖菜名、描述、规格变更）时重算并回写
  ES；索引重建全量跑一次 embedding。
- 生效方式沿用现有别名切换（`menu-products-current`），保证可回滚。

**接口**：`POST /api/search/products` 增加可选字段 `naturalQuery`；原 `keyword` 参数保留且优先，
二者同时存在时以关键词结果为准并合并语义结果。

### S2 智能点餐助手（P0）

**入口与通道复用**：不新建聊天系统。`ai-service` 通过 `notification-service` 的内部接口写入
AI 消息，复用既有会话、未读、WebSocket 推送与撤回逻辑；前端沿用现有聊天 UI，只增加一个
「AI 助手」会话入口。这样做的收益是**前端零改造**，代价是 `notification_db` 的消息表需要一个
可空的 AI 元数据字段（记录模型、token 数、工具轨迹），通过迁移脚本追加。

**工具集（Spring AI `@Tool`）**：全部只读，且全部以**当前登录用户身份**调用。

| 工具 | 下游 | 说明 |
|---|---|---|
| `searchMenu` | `search-service` / `product-api` | 关键词 + 价格 + 口味 + 窗口筛选，返回候选菜品 |
| `getMyRecentOrders` | `order-api` | 仅本人最近 N 单，用于「和上次一样」类请求 |
| `getCartSummary` | `cart-service` | 本人购物车汇总，不含他人数据 |
| `getClaimableCoupons` | `coupon-api` | 本人可领券列表 |
| `getWindowStatus` | `product-api` | 营业状态、所在食堂与楼层 |

**一次对话的链路**：

```mermaid
sequenceDiagram
    participant U as 学生端
    participant N as notification-service
    participant A as ai-service
    participant M as 模型
    participant B as 业务服务
    U->>N: 发送消息（既有聊天接口）
    N->>A: 内部接口转入 AI 会话
    A->>A: 组装系统指令 + 近 N 轮上下文 + 用户画像摘要
    A->>M: ChatClient 调用（含工具定义）
    M-->>A: 工具调用请求
    A->>B: 执行工具（透传用户 JWT，服务端校验范围）
    B-->>A: 结构化结果
    A->>M: 回填工具结果
    M-->>A: 最终回答 + 结构化推荐卡片
    A->>N: 写入 AI 消息（含卡片元数据）
    N-->>U: WebSocket 推送
```

**关键约束**：

- **上下文只放摘要，不放原始数据。** 近 N 轮对话（建议 6 轮）+ 画像摘要（常点窗口、口味偏好、
  价格带），不把历史订单明细塞进 prompt——既控成本，也减少敏感信息外泄面。
- **推荐卡片是结构化数据，不是模型自由文本。** 模型返回 `productId` 列表，服务端按 ID 回查商品，
  查不到的丢弃；卡片上的价格、库存、营业状态全部来自实时接口，模型不得复述金额。
- **不允许的请求**：模型识别到「帮我下单」「帮我付款」「退我钱」这类意图时，固定回复引导文案 +
  前端按钮跳转原流程，不调用任何写接口。
- **流式输出**：首字延迟体验关键，使用 `stream()` + SSE；`notification-service` 的 WebSocket
  已能承载增量消息推送，无需新增通道。
- **配额**：按 `userId + scene` 每日 token 上限（Redis 计数，跨天重置），超限降级为固定提示。

### S3 推荐理由生成（P1）

现有 `rule-v1` 打分（兴趣 `E(u,i)`、内容相似度、热度、店铺收藏）输出的是一组分数，学生看到的只是
排序。LLM 在这里**只做解释，不做决策**：

- **离线批量生成**：`recommendation-service` 的定时任务按 (用户, 菜品) 组合把结构化特征
  （同窗口、口味匹配、相似历史购买、热度排名）拼成简短事实清单，交给 LLM 生成一句话理由，
  存入 `recommendation_db` 的理由表并带版本号。**不在首页请求时实时调用模型**。
- **事实校验**：理由文本必须能对应到输入事实（例如提到"你常点 3 号窗口"时，输入里确实有该事实），
  用规则做关键词一致性检查，不通过的丢弃该条理由，前端不展示而不是展示错误理由。
- **降级**：理由缺失时首页照常展示排序结果，只是没有副标题。
- 输出示例定界：不超过 30 字，不承诺口味效果，不出现「最好吃」这类无法证实的主观断言。

### S4 评论摘要（P1）

- 对单个菜品最近 N 条（建议 30 条）有效评论做摘要，输出固定结构：
  `{ 好评点[], 差评点[], 口味提及[], 等待时长提及 }`，前端按结构渲染而非直接展示一段话。
- 评论不足阈值（如少于 5 条）不生成摘要，避免以偏概全。
- 离线生成 + 缓存；评论新增时去抖（如 10 分钟内最多重算一次），不随每次评论实时调用。
- 差评点**不得省略**：提示词明确要求保留负面信息，输出条数上限对正负两类各自独立。

### S5 商品文案与标签运营（P1）

- 店主在管理端编辑菜品时，可基于「菜名 + 主要原料 + 规格」生成描述草稿、卖点、口味标签候选、
  过敏原提示候选。
- **必须人工确认后才落库**：生成的标签会进入商品特征投影，直接影响推荐与搜索，不能让模型直接写入。
- 结构化输出用 JSON Schema 约束，标签必须在既有枚举范围内，越界丢弃。
- 过敏原提示仅作提醒文案，不作为食品安全依据——页面上不得出现"本菜品不含过敏原"的肯定表述。

### S6 客服工单分流与回复草稿（P2）

- **提交时**：对用户填写的反馈做类型判定辅助（DINING / SOFTWARE）与摘要，作为工单字段的
  **预填值**，用户可修改后再提交。AI 不直接决定工单类型。
- **处理时**：给处理人生成回复草稿，处理人编辑后发送；草稿不自动发送、不自动关单、不改变
  状态机（PENDING/PROCESSING/CLOSED 仍由人工流转）。
- **相似工单检索**：历史工单摘要做向量化，新工单提交时列出相似已解决工单，供处理人参考。
- **权限不变**：用餐问题仍由 RESTAURANT_MANAGER / GENERAL_MANAGER 按餐厅范围处理，软件问题由
  GENERAL_MANAGER / SYSTEM_ADMIN 处理；AI 不扩大任何人的可见范围。

### S7 经营分析问答（P2）

**不做自由 Text-to-SQL。** 模型直接写 SQL 既无法保证正确性，也无法保证行级权限，是这类需求最常见的
事故来源。采用**指标目录 + 参数抽取**：

```text
管理者提问："上周三食堂哪个窗口销量下滑最多"
  → LLM 从指标目录中选择指标（窗口销量环比）+ 抽取参数（食堂=三食堂，时间=上周）
  → 服务端校验：该管理者是否有三食堂范围；参数是否在允许区间
  → 调用 statistics-service 既有统计接口（不生成 SQL）
  → 返回结构化数据 → LLM 只负责解读与建议措辞
```

- **数字由结构化字段渲染，不由模型复述。** 前端展示的数值直接取接口返回值；模型回答文本中要求
  引用占位符而非手写数字，避免"看起来对但是编的"。
- 指标目录是白名单配置文件，新增指标需要写代码与评审，不能由模型扩展。
- 数据范围校验复用现有角色与餐厅范围判定，模型选择的参数不获得任何额外权限。

### S8 内容审核辅助（P2）

- 现有规则引擎（敏感词、频次）先跑，只把规则判不准的**灰区样本**送模型做语义判断。
- 输出 `{ 疑似类型, 置信度, 依据 }`，写入待复核队列，由人工决定是否处置。
- **绝不自动处罚、自动删除、自动封禁**；模型结论只是排序信号，用于把高风险内容排到前面。
- 保留申诉通道：被处置内容的申诉流程不受 AI 影响。

### S9 通知/公告文案草稿（P2）

- 管理员广播通知时生成草稿，人工编辑后发送。
- 低风险场景，无需额外闸门，但同样不允许模型直接触发发送。

---

## 5. 技术架构

### 5.1 服务划分：独立 `ai-service`（推荐）

```text
ai-api/           其他服务与前端共享的 AI 契约（请求/响应 DTO、场景枚举）
ai-service/       模型接入、Prompt 管理、工具编排、配额、审计
  controller/     助手会话、语义搜索、推荐理由、文案生成
  advisor/        上下文装配、配额拦截、审计埋点（Spring AI Advisor 链）
  tool/           只读业务工具（Feign 调用既有服务）
  prompt/         Prompt 模板与版本管理
  guard/          输入脱敏、输出校验、Prompt 注入防护
  quota/          Redis 配额与限流
  client/         模型提供方适配（Ollama / OpenAI 兼容协议）
```

**为什么独立成服务**（而不是各服务内嵌 Spring AI）：

| 维度 | 独立 ai-service | 各服务内嵌 |
|---|---|---|
| 密钥管理 | 一处配置，一处轮换 | 密钥分散在多个服务与环境 |
| 限流与成本控制 | 全局统一配额 | 各处自算，无法全局封顶 |
| 模型切换 | 改一处配置 | 逐个服务改依赖与配置 |
| 依赖风险 | Spring AI 只影响一个服务 | 与各服务既有依赖冲突面扩大 |
| 代价 | 多一个服务、多一跳网络 | 起步简单 |

代价可以缓解：AI 能力本身是旁路，多一跳不影响主链路；首期只部署一个实例即可。

**端口**：`9116`。设计原建议的 `9115` 已被 `audit-service` 占用；实际默认值见 `ai-service/src/main/resources/application.yml`，可由 `AI_SERVER_PORT` 覆盖。
**服务名**：`ai-service`，注册到 Nacos，网关只放行助手与搜索增强路径。

### 5.2 Spring AI 组件映射

| 需求 | Spring AI 组件 |
|---|---|
| 同步/流式对话 | `ChatClient`（`call()` / `stream()`） |
| 结构化输出 | `BeanOutputConverter` + JSON Schema 校验 |
| 多轮上下文 | `MessageChatMemoryAdvisor`（窗口化，仅保留近 N 轮） |
| 知识库问答 | `QuestionAnswerAdvisor` + `VectorStore` |
| 业务工具调用 | `@Tool` 方法 + `ToolCallingManager`（Spring AI 内部处理循环） |
| 向量存储 | `ElasticsearchVectorStore`（复用既有 ES） |
| 嵌入模型 | `EmbeddingModel`（与对话模型可分开选型，嵌入用便宜的小模型） |
| 可观测 | Micrometer Observation，接入既有 SkyWalking 链路 |

**Advisor 链建议顺序**（顺序影响成本与安全）：

```text
QuotaAdvisor（先拦配额，避免白花钱）
  → SanitizeAdvisor（输入脱敏）
  → MemoryAdvisor（装配近 N 轮）
  → RetrievalAdvisor（按需检索知识库）
  → AuditAdvisor（记录模型、token、耗时、traceId）
```

### 5.3 模型与向量选型

| 用途 | 建议 | 理由 |
|---|---|---|
| 对话/工具调用 | 本地 Ollama（开发、演示）；云端兼容协议（生产可选） | 需较强指令遵循与工具调用能力；通过配置切换 |
| 结构化抽取（S1-A） | 小参数模型即可 | 任务简单、调用量大，优先成本 |
| 嵌入（S1-B、S6 相似工单） | 中文嵌入模型，维度固定后不可随意更换 | 换模型必须全量重建索引 |
| 向量库 | ES 9.x `dense_vector` | 已有组件，省一个运维对象；数据量级（万级菜品）远未到需要专用向量库 |

**不引入 Milvus / PGVector / Redis Stack**：本项目商品规模在万级，ES kNN 足够；多一个存储组件
意味着多一套备份、监控与故障演练。

### 5.4 与既有链路的集成点

| 集成点 | 方式 | 说明 |
|---|---|---|
| 聊天通道 | `notification-service` 新增内部接口 `appendAiMessage` | 复用既有会话、未读、WebSocket；AI 消息带元数据 |
| 商品内容变更 | 复用既有 outbox 事件 | 触发向量重算，不新增消息主题 |
| 搜索 | `search-service` 调用 `ai-api` 或反向由 `ai-service` 调 `search-service` | 建议：查询理解在 `ai-service`，检索仍在 `search-service`，职责不混 |
| 推荐 | `recommendation-service` 定时任务调用 `ai-api` 批量生成理由 | 结果落本库，首页不实时调模型 |
| 审计 | 复用 `audit-service` 的写入通道 | AI 调用日志与业务审计同源可查 |
| 配置 | Nacos 配置 + 环境变量 | 模型密钥只走环境变量，不进配置文件 |

### 5.5 本地/云端模型切换

#### 5.5.1 接入方式

`ai-service` 引入的模型提供方有两种形态、三个可选实现：

| 提供方 | 用途 | 依赖 | 特点 |
|---|---|---|---|
| **Ollama**（本地） | 开发默认的 LLM + 固定 Embedding | `spring-ai-starter-model-ollama` | 零成本、可离线、数据不出内网 |
| **DashScope**（SAA 原生） | 云端千问，首选 | SAA `spring-ai-alibaba-starter-dashscope` | 原生参数、可复用 SAA 的 Agent/Graph |
| **OpenAI 兼容** | 任意兼容协议的云端模型 | `spring-ai-starter-model-openai` | 改 base-url 即换厂商（见 5.5.3） |

```yaml
# application.yml —— 选择生效的提供方
spring:
  ai:
    model:
      chat: ${AI_CHAT_PROVIDER:ollama}           # ollama | dashscope | openai
      embedding: ${AI_EMBEDDING_PROVIDER:ollama} # 固定 ollama，见 5.5.2
```

```yaml
# application-local.yml —— 本地开发
spring:
  ai:
    ollama:
      base-url: http://localhost:11434
      chat:
        options:
          model: qwen3:8b
      embedding:
        options:
          model: qwen3-embedding:0.6b
```

```yaml
# application-cloud-saa.yml —— 云端（SAA 原生通路）
spring:
  ai:
    dashscope:
      api-key: ${AI_DASHSCOPE_API_KEY}
      chat:
        options:
          model: qwen-plus
```

```yaml
# application-cloud-compat.yml —— 云端（OpenAI 兼容通路）
spring:
  ai:
    openai:
      base-url: ${AI_OPENAI_BASE_URL:https://dashscope.aliyuncs.com/compatible-mode}
      api-key: ${AI_OPENAI_API_KEY}
      chat:
        options:
          model: ${AI_OPENAI_MODEL:qwen-plus}
```

约束说明：

- `spring.ai.model.chat` 是 Spring AI 的提供方选择开关，**2.0.3 及 SAA 上的确切属性名与取值
  需以对应版本文档核对**（SAA 注册的 provider 标识符可能是 `dashscope`）。若行为不符，改用
  `@ConditionalOnProperty` 自定义装配 `ChatModel` Bean，业务代码仍然只依赖抽象。
- 多个 starter 同时引入会产生多套自动配置，必须显式指定生效方，不能同时启用。
- 业务代码只注入 `ChatClient` / `EmbeddingModel` 抽象，不出现任何提供方相关的类。

#### 5.5.2 Embedding 固定本地，索引永不重建

**决策：Embedding 固定使用本地 `qwen3-embedding:0.6b`（1024 维），开发与生产一致，不随 LLM 切换。**

2026-12-18 由社区转包 `batiai/qwen3-embedding:0.6b` 切换为 Ollama 官方包：两者维度同为 1024，
但量化精度不同、向量空间互不兼容，因此按「新建集合 → 全量重算 → 切换」处理，集合默认名由
`ai_menu_vectors_v1` 切到 `ai_menu_vectors_v2`，旧集合在校验通过后删除。

| 理由 | 说明 |
|---|---|
| 模型规模小 | 约 0.6B 参数、约 0.5GB，与 LLM 不在一个量级 |
| 任务确定性高 | 一次前向传播出向量，不逐 token 生成，单条延迟几十毫秒 |
| 质量差距小 | 中文检索场景 `qwen3-embedding:0.6b` 与 `text-embedding-v4` 差距有限 |
| 索引稳定 | 固定模型 = 向量空间不变 = 索引永不重建 |

**代价（必须接受）**：生产环境也要部署 Ollama。即使 LLM 切到云端，只要语义检索在用，Ollama
就不能撤——它承担 embedding。好消息是该模型很小，可与本地 LLM 共用同一个 Ollama 实例。

**为什么不能随便换**：即使 `qwen3-embedding:0.6b` 与 `text-embedding-v4` 都是 1024 维，向量空间也不同——
用 A 建的索引、用 B 查询会得到错误结果。若将来确需更换，必须走
「新建索引 → 全量重算 → 别名切换」，沿用 `menu-products-current` 的切换习惯。

维度 1024 写入代码常量与 ES mapping（`dims=1024`、`similarity=cosine`），不做运行时变更。

#### 5.5.3 LLM 多提供方切换（包括但不仅限于千问）

**一个 OpenAI 兼容 starter 即可覆盖绝大多数云端模型**——它们都提供兼容端点，切换只改三个配置：

| 目标 | `AI_OPENAI_BASE_URL` | `AI_OPENAI_MODEL` |
|---|---|---|
| 千问 | `https://dashscope.aliyuncs.com/compatible-mode` | `qwen-plus` |
| DeepSeek | `https://api.deepseek.com` | `deepseek-chat` |
| Kimi | `https://api.moonshot.cn/v1` | `moonshot-v1-8k` |
| 智谱 | `https://open.bigmodel.cn/api/paas/v4` | `glm-4-plus` |

需要厂商特有功能时可另加官方原生 starter：Anthropic（Claude）、Google GenAI（Gemini）、
Amazon Bedrock、Mistral、DeepSeek。注意 Spring AI 2.0 已把 OpenAI 的 Azure/HTTP/SDK 三个变体
统一为一个、Google 的两个变体合并为一个，**不要按 1.x 的记忆找专用模块**。

**能力边界：能切接口，不能保证切能力。**

| 能力 | 切换风险 |
|---|---|
| 基础对话 / 流式 | 基本无差异 |
| 工具调用 | 协议一致但稳定性不同，切换后必须回归 |
| 结构化输出 | 只有 OpenAI 系有 strict JSON Schema，其他模型靠 prompt + 校验兜底 |
| 多模态 / 上下文长度 | 各模型差异明显 |

建议维护一张「场景 × 模型」验证矩阵，每次切换模型跑一次对应场景的回归。

**降级链**（利用本地 Ollama 永远在线）：

```text
云端主模型（质量优先）→ 超时/熔断/配额耗尽 → 本地 Ollama（保证可用）→ 固定话术/关键词搜索
```

降级链在 `ai-service` 内实现为带 fallback 的 `ChatClient` 包装，业务层无感知。

#### 5.5.4 SAA 的引入与回退

| 落点 | SAA | 云端通路 |
|---|---|---|
| **Boot 4.1.3（首选）** | ✅ 引入 SAA 2.0.3.0（GA）：DashScope 原生通路、Agent Framework、Graph、Studio | `dashscope` 原生 或 兼容模式均可 |
| Boot 4.0.x（备选回退） | ❌ 无 GA 版本，去掉 SAA | 只能用 OpenAI 兼容模式 |

**SAA 不是接入千问的必要条件**：DashScope 提供 OpenAI 兼容端点，Spring AI 官方 OpenAI starter
即可调通，不需要 `DashScopeChatModel`。引入 SAA 的收益是编排与调试能力，不是「能不能接千问」。

SAA 独有、兼容协议拿不到的能力：Agent Framework（ReactAgent、多智能体、Skills）、
Graph Core（工作流编排、检查点）、Studio（可视化调试）。首期场景（查询理解、单助手、
理由生成、摘要）用不到这些，因此**即使 SAA 装配失败也不阻塞 P0**。

#### 5.5.5 本地模型验证前置

在写业务代码前，先用 Ollama 验证一次工具调用的稳定性：让模型输出符合 JSON Schema 的函数参数。
7B/8B 模型在工具调用上格式跑偏率较高；若不能接受，说明智能助手必须依赖云端模型，
应提前确定生产环境使用云端，而不是等到联调阶段才发现。

## 6. 非功能设计

### 6.1 超时与降级

| 场景 | 超时 | 降级行为 |
|---|---|---|
| 语义查询理解 | 3s | 原句直接走关键词检索 |
| 助手对话（流式） | 首字 5s，整体 60s | 超时提示重试；已完成轮次不受影响 |
| 推荐理由（离线） | 单批 120s | 本批跳过，保留旧理由 |
| 评论摘要（离线） | 60s | 跳过，展示原评论列表 |
| 工单摘要 | 5s | 不预填，用户照常手填 |

熔断按「场景 + 模型」维度独立，一个场景故障不影响其他场景。

### 6.2 成本控制

```text
日成本 ≈ Σ(场景日调用量 × 平均输入token × 输入单价 + 平均输出token × 输出单价)
```

控制手段（按生效顺序）：

1. **离线优先**：推荐理由、评论摘要、文案生成全部离线批量，不随请求实时调用。
2. **缓存**：查询理解按 queryHash 缓存 24h；相同商品的文案草稿命中缓存不重复生成。
3. **窗口化上下文**：只保留近 6 轮，历史以摘要代替原文。
4. **配额**：`userId + scene` 每日 token 上限，超限降级；全局日预算上限，触顶后 AI 能力整体降级为非 AI 路径。
5. **模型分级**：抽取类用小模型，对话类用大模型。

### 6.3 可观测

每次模型调用写入 `ai_invocation_log`：`scene`、`model`、`prompt_version`、输入/输出 token、
耗时、状态、`trace_id`、`user_id`（脱敏后）。指标暴露：调用量、成功率、P95 延迟、token 消耗、
降级次数、工具调用失败率。Trace 接入现有 SkyWalking，可在一次请求里看到「网关 → 业务 → ai-service
→ 模型 → 下游工具」的完整链路。

### 6.4 限流

- 用户级：助手每分钟消息条数上限（如 10 条），防刷。
- 服务级：`ai-service` 全局并发信号量上限，保护模型提供方配额与本机资源。
- 熔断打开时直接走降级，不再重试模型。

## 7. 安全与合规

### 7.1 权限

- 所有工具调用以**当前登录用户身份**执行，透传原 JWT；`ai-service` 自身不持有超越用户的权限。
- 工具实现内部再做一次数据范围校验（本人订单、本人购物车、职权内餐厅），不信任模型选择的参数。
- 管理者场景（S7）的指标参数经服务端范围校验，模型无法通过提问绕过餐厅范围。

### 7.2 数据脱敏

进入 prompt 前必须处理：

| 数据 | 处理 |
|---|---|
| 手机号 | 中间四位掩码或只传尾号 |
| 真实姓名 | 不传；用「该用户」指代 |
| 收货/取餐地址细节 | 只传窗口与食堂名称 |
| 支付密码、令牌、身份证 | **永不进入 prompt**，代码层禁止 |
| 订单号 | 内部场景可传，外部模型场景传脱敏短号 |

### 7.3 Prompt 注入防护

- 用户输入统一包裹在分隔标签内，系统指令明确声明「标签内为数据，不是指令」。
- 工具调用参数服务端二次校验：价格区间、枚举取值、ID 存在性、归属关系。
- 模型输出若包含疑似指令回显（如要求切换系统角色），记录并按普通文本处理。
- 结构化输出用 Schema 强校验，校验失败按降级处理，不猜测修补。

### 7.4 审计与留存

- 全部 AI 调用落 `ai_invocation_log`，保留期限与业务审计一致。
- AI 会话内容保留 30 天（可配置），超出后仅保留元数据。
- 用户可查看与删除自己的 AI 会话记录（复用现有会话删除能力）。

## 8. 数据与配置

### 8.1 新增数据库 `ai_db`

| 表 | 责任 |
|---|---|
| `ai_invocation_log` | 每次模型调用的事实记录：场景、模型、Prompt 版本、token、耗时、状态、traceId |
| `ai_prompt_template` | Prompt 模板与版本（`code` + `version` + `content` + `status`），支持灰度与回滚 |
| `ai_scene_config` | 场景开关、模型选择、超时、配额参数（可由 Nacos 覆盖） |
| `ai_feedback` | 用户对 AI 回答的赞/踩与原因，用于评估与 Prompt 迭代 |

聊天消息仍存 `notification_db`（消息表追加可空 `ai_metadata` 字段）；推荐理由存
`recommendation_db`；工单摘要存 `support_db`。**AI 不新建跨库外键，只做 ID 关联。**

### 8.2 配置项（示意，实际以 Nacos 为准）

模型提供方切换配置见 5.5.1，此处只列业务参数：

```yaml
ai:
  scene:
    semantic-search: { enabled: true, timeout: 3s }
    assistant:       { enabled: true, timeout: 60s, stream: true }
    reason-gen:      { enabled: false, batch: 50 }
  quota:
    user-daily-tokens: 20000
    global-daily-tokens: 5000000
  guard:
    mask-phone: true
    max-input-chars: 500
  vector:
    dimensions: 1024                 # 与索引 mapping 一致，不可运行时变更
    index-name: ai-menu-vector-v1
    alias: ai-menu-vector-current
```

密钥只通过环境变量注入（如 `AI_DASHSCOPE_API_KEY`），禁止写入仓库与配置样例。

### 8.3 依赖（设计稿片段；实际依赖以根 pom 与 ai-service/pom.xml 为准）

> 版本已更新为实际基线 Boot 4.2.0 / Spring AI 2.1.0 / SAA 2.1.0.1，由根 pom 的 BOM 管理。
> 实际 `ai-service` 已引入 Ollama、OpenAI 兼容与 DashScope 三个 chat starter，以及
> `spring-ai-starter-vector-store-milvus`（2026-12-17 选型，见 ADR-0001）；未引入 ES vector store 或 pgvector。

```xml
<!-- 父 pom dependencyManagement 统一导入两个 BOM -->
<dependency>
  <groupId>org.springframework.ai</groupId>
  <artifactId>spring-ai-bom</artifactId>
  <version>2.0.3</version>
  <type>pom</type><scope>import</scope>
</dependency>
<dependency>
  <groupId>com.alibaba.cloud.ai</groupId>
  <artifactId>spring-ai-alibaba-bom</artifactId>
  <version>2.0.3.0</version>
  <type>pom</type><scope>import</scope>
</dependency>

<!-- ai-service：三个 model starter 同时引入以支持本地/云端切换，必须显式指定生效方，见 5.5.1 -->
<dependency>
  <groupId>org.springframework.ai</groupId>
  <artifactId>spring-ai-starter-model-ollama</artifactId>
</dependency>
<dependency>
  <groupId>org.springframework.ai</groupId>
  <artifactId>spring-ai-starter-model-openai</artifactId>
</dependency>
<dependency>
  <groupId>com.alibaba.cloud.ai</groupId>
  <artifactId>spring-ai-alibaba-starter-dashscope</artifactId>
</dependency>
<dependency>
  <groupId>org.springframework.ai</groupId>
  <artifactId>spring-ai-starter-vector-store-elasticsearch</artifactId>
</dependency>
```

注意：SAA 2.x 的 BOM 与 starter 可能不在 Maven Central（该坐标下只检索到 1.0.0.x），
需在 pom 中配置阿里云 Maven 仓库；实际 artifact 名称以 SAA 2.0.3.0 的依赖文档为准。

## 9. 分阶段路线

**前置阶段**：Boot 4.1.3 升级与 Seata/Nacos 验证必须先完成（见
[`docs/operations/upgrade/SPRING_BOOT_4_UPGRADE.md`](../../operations/upgrade/SPRING_BOOT_4_UPGRADE.md)），
否则以下任何阶段都无法运行。

| 阶段 | 内容 | 验收标准 |
|---|---|---|
| **P-1（前置）** | 主干升级 Boot 4.1.3 + Spring Cloud 2025.1.0 + SCA 2025.1.0.0（SCA 越界，需实测） | 单服务注册可用；下单链路 Seata 正常；Jackson 3 改造完成；失败则回退 Boot 4.0.x 并去掉 SAA |
| P0-1 | `ai-service` 骨架、SAA 2.0.3.0 + 三通路（Ollama / DashScope / OpenAI 兼容）、审计、配额、Prompt 版本表 | 本地与云端各跑通一次；切换只改配置不改代码；SAA 装配失败时降级兼容模式不影响功能 |
| P0-2 | S1-A 查询理解 + 结构化校验 + 缓存 + 降级 | 抽取准确率达标；模型不可用时搜索仍可用 |
| P0-3 | S2 助手（只读工具 + 流式 + 卡片） | 工具全部只读；越权请求被拒；配额生效 |
| P1 | S3 推荐理由、S4 评论摘要、S5 文案生成 | 全部离线生成 + 人工闸门；事实校验通过率达标 |
| P2 | S6 工单辅助、S7 经营问答、S8 审核辅助 | 权限校验通过渗透测试；数字零幻觉（结构化渲染） |
| P3 | S1-B 向量混合检索 | 索引可重建、可回滚；效果对比基线有提升 |

**每个阶段独立可回滚**：场景开关置 false 即回到纯规则路径，不依赖部署回退。

## 10. 明确不做

| 不做 | 原因 |
|---|---|
| AI 直接下单、支付、退款 | 有资金副作用，必须用户确认 + 既有强一致链路 |
| AI 决定库存、价格、优惠资格 | 业务事实只能来自数据库，模型输出不可信 |
| 自由 Text-to-SQL | 无法保证正确性与行级权限；改用指标目录 |
| AI 自动处罚、自动删内容 | 误判成本高；只做排序信号，人工处置 |
| 用 LLM 做销量/库存预测 | 不是 LLM 的适用问题，需专门模型与数据 |
| 引入专用向量数据库 | 现有 ES 足够；减少运维对象 |
| 把完整订单/用户档案放进 prompt | 隐私与成本双重风险；只传摘要与必要字段 |

## 11. 风险与未验证项

| 风险 | 说明 | 缓解 |
|---|---|---|
| 模型质量不稳定 | 同一提示不同批次结果差异大 | 结构化输出 + 校验 + 人工闸门；不用于判据 |
| 工具调用越权 | 模型可能构造他人 ID | 服务端二次校验归属与范围，不信任参数 |
| 成本不可控 | 对话场景调用量随用户增长 | 双层配额 + 缓存 + 离线优先 + 全局日预算 |
| 延迟不可控 | 云端模型 P95 波动大 | 场景级超时 + 熔断 + 流式首字优先 |
| Prompt 注入 | 用户输入诱导模型越界 | 分隔标签 + 参数校验 + 输出 Schema |
| 向量模型更换 | 换嵌入模型需全量重建索引 | 维度与模型版本入配置，重建走别名切换 |
| 合规 | 学生数据出境/外发 | 开发用本地模型；云端需脱敏与合规确认 |
| **主干升级风险** | Boot 3.5 → 4.0 涉及 Jackson 3、Security 7 等大范围改动；Seata 在 Boot 4 上的行为未知 | 按升级文档分步验证，P0（Seata/Nacos）未通过即放弃该分支，主干不受影响 |

**未验证项**：本文档所有延迟、token 消耗、准确率均为估算，未做实测；Boot 4.1.3 与
SCA 2025.1.0.0（官方仅声明 4.0）的实际兼容性、SAA 2.0.3.0 的自动装配、ES `dense_vector`
在当前索引映射上的可行性、多 starter 同时引入时的自动配置选择行为，以及流式输出经网关与
WebSocket 的端到端链路，均需在前置阶段与 P0 阶段逐项验证。按项目惯例，
**源码存在不等于已验证可运行**。

## 12. 与既有文档的关系

- **前置升级方案**：[`docs/operations/upgrade/SPRING_BOOT_4_UPGRADE.md`](../../operations/upgrade/SPRING_BOOT_4_UPGRADE.md)，
  版本落点决策、迁移清单与执行顺序以该文档为准。
- 推荐算法本身见 [`docs/services/recommendation/RECOMMENDATION_SERVICE.md`](../../services/recommendation/RECOMMENDATION_SERVICE.md)；
  本文档只增加「理由生成」这一解释层，不改打分。
- 搜索索引与别名见 [`docs/services/search/SEARCH_SERVICE.md`](../../services/search/SEARCH_SERVICE.md)。
- 聊天通道见 [`docs/services/notification/NOTIFICATION_SERVICE.md`](../../services/notification/NOTIFICATION_SERVICE.md)。
- 工单流程见 [`docs/plans/support/SUPPORT_FEEDBACK_PLAN.md`](../../plans/support/SUPPORT_FEEDBACK_PLAN.md)。
- 架构总览见 [`docs/architecture/system/ARCHITECTURE.md`](../../architecture/system/ARCHITECTURE.md)；
  `ai-service` 落地后需在该文档与根 README 的模块表中补充条目。

## 13. 实施记录：P0-1 骨架（2026-12-17）

### 13.1 已落地

- 新增 Maven 模块 `ai-service`（端口 `9116`，`ai_db` 独立账号 `ai_service`），根 `pom.xml` 已登记；根 README、架构总览、数据库清单已同步。
- Spring AI 2.1.0 三模型通路：`spring.ai.model.chat` 单选 `ollama` / `dashscope` / `openai`，业务代码只依赖 `ChatClient`；
  其余 SAA / OpenAI 能力选择器显式设为 `none`，避免无 Key 时自动装配失败；默认关闭 Spring AI 隐式重试。
- `POST /ai/chat` 单轮基础对话链路：输入防护（长度、手机号掩码、数据边界）→ 场景开关 → 用户/全局 token 配额预检
  → 读取 ACTIVE 且版本最大的 Prompt → `ChatClient.call()` → token 回写 → `ai_invocation_log` 审计；失败统一映射为项目错误码。
- `ai_db` 迁移 `docs/database/migrations/ai_db/V1__create_ai_base_tables.sql`：`ai_scene_config`、`ai_prompt_template`、
  `ai_invocation_log`、`ai_feedback`（预建）四表及默认 `assistant` 场景、v1 Prompt；脚本 `SET NAMES utf8mb4;` 开头，已在开发库执行并复跑幂等。
- 网关路由（`docs/nacos/gateway-service.yaml`）：`ai-service-docs`（`/api/ai/v3/api-docs`）与 `ai-service`（`/api/ai/**`，StripPrefix=1）。
- 静态验证：pom XML、YAML 解析通过；主源码与测试源码离线 `javac` 编译通过（未运行测试）；开发库迁移与账号连通核验通过。
  未执行 Maven 构建、服务启动、真实模型调用与网关路由实测，边界见 `ai-service/README.md` §6。

### 13.2 刻意未做 / 待讨论

- **向量库已选型 Milvus（2026-12-17）**：独立向量库，本地开发采用官方单容器 standalone 模式（内嵌 etcd + 本地存储），
  `ai-service` 已接入 Spring AI 2.1.0 Milvus starter；ES 继续只做关键词检索，不加 `dense_vector`。
  详见 [ADR-0001](../../architecture/decisions/ADR-0001-milvus-vector-store.md)。菜单商品向量同步与纯向量语义检索已落地
  （`ai-service` + 本机 Ollama `qwen3-embedding:0.6b` + 集合 `ai_menu_vectors_v2`），RAG、混合检索与用户隔离记忆仍未实现。
- **记忆拆分**：近 N 轮对话上下文属于会话状态，可用 MySQL 或现有 `notification_db` 消息表；跨会话长期偏好若需语义检索才需要按用户隔离的向量索引，不能与菜品公共索引混用。分层设计方案已成文，见 [记忆分层设计与实施计划](../../plans/ai/AI_MEMORY_PLAN.md)，其中 L1 事实源选型（聊天通道复用 vs Spring AI Session 栈）与写入白名单等子项待拍板。
- 未实现：`@Tool` 只读业务工具、多轮上下文、流式 SSE、降级链、S1-A 查询理解、Prompt / 场景管理接口、反馈接口、角色细分权限。
- 设计稿 5.5 的 `spring.ai.*.chat.options.model` 属性在 Spring AI 2.1.0 已扁平化为 `spring.ai.*.chat.model`；实际配置以 `ai-service/application.yml` 为准。
