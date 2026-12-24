# ai-service

校园食堂点餐系统的独立 AI 基础能力服务：统一装配 Spring AI 2.1.0 的聊天模型通路，提供场景开关、版本化 Prompt、输入防护、token 配额、会话记忆、模型降级链与模型调用审计；并通过本地 Ollama embedding + Milvus 提供菜单菜品的向量入库与语义检索。当前已落地 **助手多轮对话（只读工具 / 会话压缩 / SSE 流式 / 反馈）、帮助中心与古诗知识库 RAG、搜索查询理解（`search_intent`）以及事件驱动菜单向量同步**；混合检索的 RRF 融合与实时回查在 `search-service` 侧实现，本服务只提供向量候选与意图理解。完整能力现状与未完成项见 [`docs/features/ai/AI_GAP_STATUS_2026-12-23.md`](../docs/features/ai/AI_GAP_STATUS_2026-12-23.md)（含 2026-12-24 复核更新）。

> AI 是增强层，不是业务判据层：当前不调用任何业务写接口，也不把模型输出当作金额、库存、订单状态、优惠资格或退款额度的事实来源。业务浏览、下单、支付不依赖本服务可用性。

## 1. 已落地范围

| 能力 | 状态 | 说明 |
|---|---|---|
| 独立 Maven 模块与启动入口 | ✅ | 端口 `9116`，注册 Nacos 服务名 `ai-service` |
| 无状态 JWT 资源服务器 | ✅ | 复用 `auth-service` 的 RSA 公钥、Redis 注销黑名单与 `JwtUserIdentity` 内部身份解析 |
| 三模型通路装配 | ✅ | Ollama（默认）/ SAA DashScope / OpenAI 兼容协议，由 `AI_CHAT_PROVIDER` 单选项切换 |
| `POST /api/ai/chat` 对话（仅 `CUSTOMER`） | ✅ | 输入防护 → 场景开关 → 配额原子预留 → Prompt 版本 → 并发槽位 → 模型网关（熔断/重试/备用链）→ 按实际用量结算 → 调用审计与指标；非 `CUSTOMER` 角色返回 403 |
| 会话上下文（L1 会话记忆） | ✅ | 会话表 `AI_SESSION` / `AI_SESSION_INDEX` / `AI_SESSION_EVENT` 已建；Spring AI Session 栈由本服务显式装配；请求带 `conversationId` 即按轮数与 token 预算装载历史。会话不可用时降级为无上下文，不影响回答 |
| 会话压缩与摘要 | ✅ | 轮数超 `context-turns` 或 token 超 `context-max-tokens` 即触发：窗口内保留最近 `summary-keep-turns` 轮原文，更早的对话由模型折成会话内合成摘要。压缩在回答返回后异步执行，不计入用户配额，按 `assistant_compact` 场景码单独记审计 |
| 展示侧消息通道 | ✅ | 回答生成后写入 `ai_db.ai_message_outbox`（一条任务含用户消息与 AI 回答），投递器定时扫描并送到通知侧 `/internal/chat/ai-turn` 落库；前端用 HTTP 响应渲染，消息页是异步补齐后的收敛结果 |
| 流式对话（SSE） | ✅ | `POST /ai/chat/stream`（`text/event-stream`，`SseEmitter`）增量输出，协议区分 `reasoning` / `content` 分片；学生端分片接收与 Nginx 转发配置已接。真实部署、模型流式与断连计费尚未运行验证 |
| 知识库 RAG | ✅ | 知识文档上传登记、解析切块、异步索引、检索闭环；独立集合 `ai_knowledge_vectors_v1`；`help_center` 场景（无依据拒答）与 `poetry` 古诗场景已接；Vue 管理端已有知识库页面。语料治理与引用追溯运行验证待补 |
| 搜索查询理解 | ✅ | `POST /ai/search/understand`（仅 `CUSTOMER`）：`search_intent` 场景，Prompt v3（V17，正面少样本）输出结构化 `SearchIntent`，服务端按词表归一化并按原句确定性校正价格方向与窗口/分类编号；意图缓存（24h）与降级由 `search-service` 负责。仅支持单轮查询，多轮追问改写未实现 |
| 业务只读工具（`@Tool`） | ✅ | 五个只读工具 `searchMenu` / `getMyRecentOrders` / `getCartSummary` / `getMyCoupons` / `getOpenWindows`，经 Spring AI `ToolCallingAdvisor` 执行；以当前登录用户身份透传 JWT，用户 ID 只从 JWT 解析，模型参数一律视为不可信并做范围夹取与脱敏；每次调用写 `ai_db.ai_tool_call_log`（只记工具名、参数摘要、耗时、状态与错误码）。带参工具入参声明为 `Object` 并做归一化，容忍小模型把字符串/整数填成对象或数组 |
| 输入防护 | ✅ | 长度上限（按 Unicode 码点）、手机号掩码、`<user_input>` 数据边界与固定安全说明 |
| 场景开关与参数 | ✅ | `ai_scene_config.enabled` 关闭后直接 503，不调用模型。V18 下沉场景级 `timeout_ms`、`max_user_concurrency`、`scene_daily_tokens`、`thinking_enabled`（数值列 NULL 沿用全局默认，思考开关仅落库与展示）；已登记场景：`assistant`、`help_center`、`poetry`、`search_intent`；对话请求可带 `scene` 选择，默认 `assistant`，未知编码按输入错误拒绝 |
| 古诗场景 | ✅ | `scene=poetry`：先检索 `tang-poetry` 与 `tang-author`，再收敛为「作者一致 → 诗作优先 → 同篇最多两块」；同题多作者且问题未点名作者时直接反问不调模型；Prompt v2 要求背诵类逐字复制片段、作者不符不得使用；命中才附来源，未命中降级为通用知识回答且不装配业务工具。**仅完成源码与单测，未运行 Maven，未做运行期验证** |
| Prompt 版本化 | ✅ | `ai_prompt_template`，按 `status=ACTIVE` 且 `version` 最大者读取，版本号写入调用日志；已增短 TTL 内存缓存（默认 30s，启用新版本事务提交后主动失效）与模板变量白名单校验 |
| 反馈接口与管理汇总 | ✅ | `POST /api/ai/feedback`（赞 1 / 踩 -1 + 可选原因，归属与成功状态校验、并发重复提交幂等更新）；`GET /api/ai/admin/feedback/summary`（`SYSTEM_ADMIN` 专属，按场景/提供方/模型/时间窗聚合负面率与 Top 10 负面原因）；对话响应 `invocationId` 关联调用审计主键。学生端赞踩/改评与 Vue 管理端反馈看板已接，真实部署端到端联调待验证 |
| 配置管理接口 | ✅ | `SYSTEM_ADMIN` 可查询场景、整行更新场景（启停 + 超时/并发/每日配额/思考开关）、查看 Prompt 版本、新建 DRAFT 版本并启用；启用时锁定场景配置行串行化，归档旧 ACTIVE 后再激活目标版本；Prompt 正文不入审计流水与日志。Vue 管理端已接「AI 场景与 Prompt」页 |
| token 配额与并发限流 | ✅ | 用户 + 场景、用户总量、全平台三级每日 token 上限；调用前用 Lua 原子预留、调用后按实际用量校正，失败调用释放预留。另设用户级与全平台级在途请求上限，超出直接 429，不排队 |
| 模型降级与熔断 | ✅ | 按提供方维度在 Redis 记录连续失败与半开探测：瞬时失败（连接、超时、429/5xx）在同一跳内有限重试，确定性失败不重试；主模型不可用时按配置切换 OpenAI 兼容备用端点（`ai.fallback.enabled` 默认 `true`，密钥为空时链长为 1）；每次尝试写失败审计，整条链失败返回 `AI_503_07`。2026-12-23 已用百炼 `glm-5.4` 完成真实备用跳验证 |
| 模型调用审计 | ✅ | `ai_invocation_log`，成功/失败都记；逐跳记录失败尝试，成功行记录实际生效的提供方与模型；不保存 Prompt 正文、用户输入和模型回答 |
| 运行指标 | ✅ | Micrometer 指标：调用量与耗时（P50/P95）、token 消耗、配额/并发拒绝、向量检索耗时与命中数、向量同步结果与最近成功同步时间；`/actuator/metrics` 已对 `SYSTEM_ADMIN` 放行（2026-12-21 实测：无令牌 401、管理员 200 暴露 14 个 `ai.*` 指标） |
| 网关路由与接口文档 | ✅ | `docs/nacos/gateway-service.yaml` 增加 `/api/ai/**` 与 `ai-service-docs` |
| 数据库迁移 | ✅ | `docs/database/migrations/ai_db/V1__create_ai_base_tables.sql`，已在开发库执行并复跑幂等 |
| Milvus 向量库接入 | ✅ | 2026-12-17 选定 **Milvus**；引入 `spring-ai-starter-vector-store-milvus`，集合 `ai_menu_vectors_v2`（1024 维、HNSW、COSINE） |
| 菜单向量入库 | ✅ | `POST /api/ai/vectors/menu/sync?force=false`：从 `product-service` 内部接口拉取可检索商品快照，调用本地 Ollama `qwen3-embedding:0.6b` 生成 1024 维向量，按内容 hash 差量写入 Milvus；登记表 `ai_vector_document` 支撑幂等、清理下线菜品与失败重试；metadata 含 `schemaVersion=v2`、`sourceType` 与 `snapshotAt` 快照时间 |
| 事件驱动向量增量同步 | ✅ | `ProductVectorRefreshConsumer` 消费商品目录变更事件，按商品/窗口增量刷新，失败交 Broker 重投、耗尽进死信；保留启动补偿与每日全量对账兜底（2026-12-21 落地，时效 SLA 指标未定义） |
| 菜单语义检索 | ✅ | `POST /api/ai/vectors/menu/search`：COSINE 相似度召回，支持 `windowId` / `restaurantId` / `categoryId` 过滤与 `minSimilarity`、`topK` 阈值；只读，结果仅作候选，命中带 `sourceType` 与 `snapshotAt` 供调用方判断新鲜度 |
| 单条测试入库 | ✅ | `POST /api/ai/vectors/test/ingest`：不依赖商品服务，直接按请求文本调用 Ollama embedding 并写入 Milvus，用于单独验证向量链路；来源类型 `test_ingest`，不进入菜单检索 |
| 测试向量检索 | ✅ | `POST /api/ai/vectors/test/search`：与测试入库配套，只检索 `test_ingest` 来源文档，用于验证写入后能被语义命中；只读、管理员角色 |
| 测试向量清理 | ✅ | `POST /api/ai/vectors/test/cleanup`：只删除 `test_ingest` 来源的向量与登记，先删向量再删登记；管理员角色，写入管理审计 |
| 向量同步定时任务 | ✅ | 启动后差量同步一次（失败按间隔重试，直到成功一次），默认每天 `04:10` 增量对账；Redis 分布式租约防止多实例并发同步 |

### 1.1 当前明确未实现

> 完整的缺口台账（按 P0 → P1 → P2 编号，共 22 项，含现状代码位置、影响、建议方案、验收标准与推进顺序）见 [`docs/features/ai/AI_CAPABILITY_GAPS.md`](../docs/features/ai/AI_CAPABILITY_GAPS.md)。以下只列与本服务代码直接相关的部分。

- **多轮追问改写与评测集未落地**：单轮查询理解已实现（`POST /ai/search/understand`，Prompt v3 / V17，含原句价格与编号校正）；`AiSearchIntentRequest` 只接收单句 `query`，尚无「合并上一轮槽位」的多轮追问改写；也没有 50–200 条评测集与纯向量基线，查询理解与 RRF 融合的准确率无法量化，权重仍为初始值（D-EVAL）。S6 相似工单检索、用户隔离长期记忆集合仍未实现。
- **混合检索的剩余边界**：RRF 融合与实时回查在 `search-service` 落地并已网关实测；2026-12-24 快照新增 `mandatoryTasteTags`（固定口味）后已重建 ES 索引并默认开启 `taste-filter-enabled=true`（包含用 `tasteTags`、排除只用 `mandatoryTasteTags`，可调口味菜品不再被误杀）；剩余为评测集与权重调参（D-EVAL）。
- **向量同步时效指标待补**：事件驱动增量同步已落地（见上表），但「商品变更到可检索」的 SLA 指标未定义，事件丢失由每日对账补齐的演练未做。
- **会话清理与「清空历史」入口已落地（单测通过，运行期未演练）**：`AiSessionCleanupTask` 每日 `03:30`（`ai.memory.cleanup-cron`）按租约清理过期 Spring AI 会话与超期 `ai_message_outbox`；`notification-service` 的 `AiChatRetentionTask` 每日 `03:15`（`notification.chat.ai-retention-cron`，默认保留 7 天、每批 200 条、最多 10 批）清理过期 AI 会话及其消息、已读与 outbox；用户侧新增 `DELETE /api/ai/chat/history`（仅 `CUSTOMER`）联动清空 Spring AI 会话、投递账本与通知侧 AI 会话，学生端助手页已有「清空」入口。定向单测通过，重启服务与网关端到端清空链路待验证。
- **画像（L2）与跨会话长期记忆（L3）未实现**：当前只有会话上下文与压缩摘要，没有用户画像与长期偏好记忆。
- **展示侧消息是异步补齐的**：AI 回答先走 HTTP 响应渲染，消息页里的记录由投递任务异步落库，存在秒级窗口；投递失败按退避重试，超过上限后停止自动重投（告警规则尚未配置）。2026-12-21 冒烟发现 `notification-service` 只为 `CUSTOMER` 创建 AI 会话，非学生调用 `/ai/chat` 的展示消息投递会 403 重试；2026-12-24 已将 `/ai/chat` 与 `/ai/chat/stream` 收紧为仅 `CUSTOMER`（`@PreAuthorize("hasRole('CUSTOMER')")`），非学生角色直接 403，不再产生必然失败的投递，管理侧 AI 能力后续另设通道。
- **业务工具只读且参数语义受模型能力限制**：五个只读工具已落地（见上表），无写业务数据能力；本地 `qwen2.5:1.5b` 会把参数描述文字填入字符串入参（如 `getOpenWindows` 的 `keyword`），导致过滤无结果，工具本身仍 `SUCCESS` 且如实作答；越权构造（他人订单号/餐厅）只做代码层校验与单测，未做真实链路演练。换用支持原生 function calling 的模型可改善。
- **流式输出运行验证待补**：`POST /ai/chat/stream` SSE、模型增量输出、学生端分片接收与 Nginx 转发配置已落地；真实部署、模型流式输出、思考增量 token 计费与客户端断连中止上游调用尚未演练。
- **备用模型预算待定**：`ai.fallback.enabled` 在 `application.yml` 中默认已是 `true`，2026-12-23 已用百炼 `glm-5.4` 验证真实备用跳与真实 Redis/审计联动；2026-12-24 已在 `.env.example` 补齐 `AI_FALLBACK_*` 变量与注释并修正配置注释；api-key 为空时链长仍为 1，云端日常预算上限未定（D-FALLBACK-KEY）。
- **Prompt / 场景管理**：服务端管理接口、模板变量白名单校验、Prompt 30s 短 TTL 缓存已完成；2026-12-24 V18 将场景级超时/并发/每日配额/思考开关下沉到 `ai_scene_config` 并接入配额、限流与网关超时，Vue 管理端已新增「AI 场景与 Prompt」页（`AiConfigView.vue`）。**剩余**：Prompt 灰度发布未做（D-PROMPT-GRAY）；`thinking_enabled` 仅落库与展示，模型层尚未接入；管理端写接口的运行期验证与并发压测待做。
- **反馈端到端验证待补**：`POST /api/ai/feedback` 与 `GET /api/ai/admin/feedback/summary` 服务端、学生端赞踩/改评与管理端汇总看板均已接入；真实部署端到端联调与真实数据积累待验证。
- **角色控制覆盖对话与管理接口**：`/ai/chat` 与 `/ai/chat/stream` 仅 `CUSTOMER`（`@PreAuthorize("hasRole('CUSTOMER')")`，2026-12-24 收紧，管理侧 AI 能力后续另设通道），`/ai/search/understand` 仅 `CUSTOMER`，`/ai/vectors/menu/search` 保持已认证用户可用；`/ai/vectors/menu/sync`、`/ai/vectors/test/**`（含 `test/cleanup`）与 `/ai/admin/**` 通过 `@PreAuthorize` 限制 `SYSTEM_ADMIN` / `GENERAL_MANAGER`，写接口写入管理操作审计，测试检索只读豁免审计。菜单检索的窗口/餐厅/分类过滤 ID 在服务层再次校验为正数，防止内部调用绕过 Bean Validation。后续新增管理接口须沿用同一方法级角色限制。

## 2. 接口

网关统一前缀 `/api`，经网关访问需携带 `Authorization: Bearer <accessToken>`；服务直连时路径不含 `/api`。除 `/ai/ping`、健康检查与接口文档外，全部端点要求认证。

### 2.1 存活探测

```http
GET /api/ai/ping
```

返回固定运行提示 `{"code":"COMMON_000","message":"操作成功","data":"ai service is running!"}`。该接口不访问数据库、Redis 或模型，不能代表模型链路可用。

### 2.2 助手多轮对话

```http
POST /api/ai/chat
Authorization: Bearer <accessToken>
Content-Type: application/json

{ "message": "今天食堂有什么清淡不辣的推荐？", "conversationId": "上一次响应返回的 36 位 UUID", "scene": "assistant" }
```

- 仅 `CUSTOMER` 角色可调用（`@PreAuthorize("hasRole('CUSTOMER')")`，`/ai/chat` 与 `/ai/chat/stream` 同）；其他角色返回 403 `COMMON_403`，管理侧 AI 能力后续另设通道。
- `message` 必填，静态校验上限 4000 字符；实际放行还受 `ai.guard.max-input-chars`（默认 500）约束。为空返回 `AI_400_01`，超过上限返回 `AI_400_02`。
- `conversationId` 可选，必须是 36 位 UUID：为空时服务端生成一个；带值时先校验会话归属，不属于本人直接拒绝（`COMMON_403`），不会读到他人历史。它同时是会话标识与展示会话的关联键，客户端原样回传即可延续上下文。
- `scene` 可选，默认 `assistant`；只接受已登记的场景编码（忽略大小写），未知编码返回 `AI_400_01`，已知但关闭返回 `AI_503_02`。该字段只选择服务端配置的 Prompt 与配额维度，不能指定模型、Prompt 或用户身份。
- 会话上下文由 `ai_db` 的会话表承载：默认装载最近 6 轮、受 1200 token 预算裁剪，超预算异步压缩为摘要；TTL 7 天；记忆不可用时降级为无上下文回答。回答与展示消息异步落库（`ai_message_outbox` → `notification-service` 内部接口），后者仅面向 `CUSTOMER` 会话。
- 用户身份只取自已验签 JWT 的 `sub`（内部用户编号），请求体不能指定用户、模型或 Prompt。
- 当前没有业务工具，模型只能给出通用建议并说明无法查询实时数据，不会编造具体菜品/金额。

成功响应（示意）：

```json
{
  "code": "COMMON_000",
  "message": "操作成功",
  "data": {
    "scene": "assistant",
    "conversationId": "3f6c9a1e-4f2b-4a77-9b1e-7d0c5e2a8b34",
    "answer": "……",
    "provider": "ollama",
    "model": "qwen2.5:1.5b",
    "promptVersion": 1,
    "inputTokens": 210,
    "outputTokens": 56,
    "totalTokens": 266,
    "durationMs": 1830
  }
}
```

清空本人对话历史：

```http
DELETE /api/ai/chat/history
Authorization: Bearer <accessToken>  // 仅 CUSTOMER
```

- 仅 `CUSTOMER` 角色可调用（与对话入口一致）；学生端助手页右上角「清空」调用该接口。
- 依次删除本人 `ai_db` Spring AI 会话、`ai_message_outbox` 投递账本，再调用 `notification-service` 内部接口 `POST /internal/chat/ai-history/clear` 删除通知侧 AI 会话及其消息、已读与事件 outbox；通知侧失败时返回 `COMMON_503`（不谎报成功，已删部分按幂等重试）。
- 返回 `data` 为通知侧删除的会话数（无会话时为 `0`）。内部令牌缺失时直接拒绝（`COMMON_503`）。

### 2.3 菜单向量同步

```http
POST /api/ai/vectors/menu/sync?force=false
Authorization: Bearer <accessToken>  // 角色须为 SYSTEM_ADMIN 或 GENERAL_MANAGER
```

- 从 `product-service` 内部接口 `GET /internal/products/search/windows`、`GET /internal/products/search/windows/{windowId}/documents` 拉取可检索商品快照，请求头透传 `internal.scope.token`。
- 文档 ID 为 `menu:{productId}`；向量文本由菜品名、分类、档口、餐厅、餐厅位置、菜品描述拼接，元数据写入 `productId`、`windowId`、`restaurantId`、`categoryId`、价格、图片、来源与内容 hash 等扁平字段。
- 默认差量：只有 `contentHash`、`embeddingModel`、`embeddingDimension` 或 `schemaVersion` 变化才重算；`force=true` 强制全部重算。源端已不存在的文档会先从 Milvus 删除，再清理登记表。
- **增量刷新（事件驱动）**：订阅 `product-service` 的 `product-search-refresh-v1`（消费组 `ai-vector-menu-v1`，与 ES 索引 `product-search-index-v1`、推荐 `recommendation-product-refresh-v1` 互相独立）。`productId` 为空表示窗口级变更，刷新该窗口全部菜品；非空表示单菜品变更，只刷新这一条。事件只当触发信号：消费端始终回查最新快照再比对哈希，重复与乱序消费天然幂等。
- 登记表 `ai_vector_document` 新增 `window_id`：窗口停用后商品服务返回空快照，只能靠它反查该窗口曾登记的全部 `docId` 并删除；历史行为 NULL，部署后执行一次 `force=true` 全量同步回填。
- 三条路径（全量 / 窗口级 / 菜品级）共用同一套差量规则与写入顺序；全量与增量共用锁键 `scheduler:lock:ai-vector-menu-sync`，增量租约默认 20 秒（`AI_VECTOR_MENU_INCREMENTAL_LOCK_LEASE_SECONDS`），全量默认 600 秒。全量持锁期间到达的增量会安静跳过，由每日对账兜底；本地没有 RocketMQ 时设 `AI_VECTOR_EVENTS_ENABLED=false` 关闭消费，服务仍可正常启动。
- 幂等与失败行为：Milvus 不支持 upsert，写入前先删除旧向量；每条登记行在写入前先移除，任一步失败后下次同步会把它当作待重建文档重试。全流程持有 Redis 租约 `scheduler:lock:ai-vector-menu-sync`，并发手工触发返回 409（`COMMON_409`），定时任务遇到租约占用直接跳过。
- 同步接口是管理写操作，受 `@Audited(action="AI_VECTOR_MENU_SYNC")` 审计。

成功响应（示意）：

```json
{
  "code": "COMMON_000",
  "message": "操作成功",
  "data": {
    "collectionName": "ai_menu_vectors_v2",
    "embeddingModel": "qwen3-embedding:0.6b",
    "embeddingDimension": 1024,
    "schemaVersion": "v1",
    "force": false,
    "totalDocuments": 77,
    "indexedDocuments": 3,
    "skippedDocuments": 74,
    "removedDocuments": 0,
    "durationMs": 1520
  }
}
```

### 2.4 菜单语义检索

```http
POST /api/ai/vectors/menu/search
Authorization: Bearer <accessToken>
Content-Type: application/json

{ "query": "清淡不辣的粉面", "topK": 8, "minSimilarity": 0.25, "windowId": 3, "restaurantId": 1, "categoryId": 2 }
```

- `query` 必填，服务端按 Unicode 码点校验不超过 `ai.vector.search.max-query-chars`（默认 200）；`topK` 默认 `8`、上限 `20`；`minSimilarity` 取 `[0,1]`，未传用 `0.25` 且作为最终结果下限。
- `windowId` / `restaurantId` / `categoryId` 为可选精确过滤条件，过滤表达式始终附加 `sourceType == "menu_product"`，避免未来同集合混入其它来源时误召回。
- 只读查询，带 `@AuditCoverageExempt` 不写管理操作审计。
- **消费契约**：该接口只做候选召回。每条命中带 `sourceType`（来源域，菜单固定 `menu_product`）与 `snapshotAt`（该菜品数据从商品服务读取的时间，ISO-8601 UTC）；调用方据此判断新鲜度，展示或下单前必须用 `productId` 回查商品服务的实时价格、库存与上下架状态。`snapshotAt` 为空表示该文档由旧版本同步写入、尚未重建，按「新鲜度未知」处理。
- 返回 `hits` 按相似度降序，每条 `score` 为 COSINE 相似度（0–1）。向量库未装配、Milvus 或 embedding 不可用时返回 `AI_503_05`。

成功响应（示意，只列一条命中）：

```json
{
  "code": "COMMON_000",
  "message": "操作成功",
  "data": {
    "query": "清淡不辣的粉面",
    "topK": 8,
    "minSimilarity": 0.25,
    "hits": [
      {
        "docId": "menu:123",
        "sourceType": "menu_product",
        "snapshotAt": "2026-12-18T02:10:00Z",
        "productId": 123,
        "productName": "青菜鸡蛋面",
        "description": "少油少盐，不辣",
        "categoryId": 2,
        "categoryName": "面食",
        "windowId": 3,
        "windowName": "一食堂面食窗口",
        "restaurantId": 1,
        "restaurantName": "第一食堂",
        "restaurantLocation": "东区",
        "price": 9.50,
        "imageUrl": "https://example.com/p/123.png",
        "score": 0.8123
      }
    ]
  }
}
```

### 2.5 单条测试入库与测试检索

测试入库：

```http
POST /api/ai/vectors/test/ingest
Authorization: Bearer <accessToken>  // 角色须为 SYSTEM_ADMIN 或 GENERAL_MANAGER
Content-Type: application/json

{ "title": "链路测试", "content": "这是一条测试菜品向量，用于验证 Ollama embedding 与 Milvus 入库。" }
```

- 不读取 `product-service` 快照、不依赖 `internal.scope.token`，直接调用当前配置的本地 Ollama embedding 写入 Milvus，适合单独排查向量链路。
- 每次生成独立主键 `t:<32 位十六进制>` 与来源类型 `test_ingest`，不会覆盖 `menu:{productId}` 菜品向量，也不会出现在菜单语义检索结果中；下一次菜单向量同步会把它当作过期登记清理，也可调用 `POST /api/ai/vectors/test/cleanup` 立即清理。
- `content` 必填，按 Unicode 码点不超过 2000 字符；`title` 可选，不超过 100 字符。写入使用 `delete-before-add` 顺序并同步登记 `ai_vector_document`，任一步失败统一返回 `AI_503_06` 并记录服务端日志。
- 管理写操作，受 `@Audited(action="AI_VECTOR_TEST_INGEST")` 审计。

成功响应（示意）：

```json
{
  "code": "COMMON_000",
  "message": "操作成功",
  "data": {
    "collectionName": "ai_menu_vectors_v2",
    "docId": "t:9f2c4d7e8a1b4c6d9e0f1a2b3c4d5e6f",
    "sourceType": "test_ingest",
    "embeddingModel": "qwen3-embedding:0.6b",
    "embeddingDimension": 1024,
    "schemaVersion": "v1",
    "contentHash": "64 位 SHA-256 十六进制",
    "contentLength": 34,
    "durationMs": 420
  }
}
```

配套测试检索：

```http
POST /api/ai/vectors/test/search
Authorization: Bearer <accessToken>  // 角色须为 SYSTEM_ADMIN 或 GENERAL_MANAGER
Content-Type: application/json

{ "query": "测试菜品向量", "topK": 5, "minSimilarity": 0.0 }
```

- 过滤表达式固定限定 `sourceType == test_ingest`，只返回测试入库写入的文档，不会召回真实菜单菜品；`query` 长度、`topK` 与 `minSimilarity` 校验和默认值沿用菜单检索配置。
- 返回 `hits` 每项包含 `docId`、`title`、`text`、`contentHash`、`score`，其中 `docId` 与 `contentHash` 可与入库响应核对，`score` 为 COSINE 相似度。
- 只读诊断接口，显式 `@AuditCoverageExempt` 不计入管理操作审计；Milvus/embedding 异常返回 `AI_503_05`。

显式清理测试向量：

```http
POST /api/ai/vectors/test/cleanup
Authorization: Bearer <accessToken>  // 角色须为 SYSTEM_ADMIN 或 GENERAL_MANAGER
```

- 只删除 `sourceType == test_ingest` 的向量与登记，不触碰真实菜单文档；删除顺序为先删 Milvus 向量、再删登记行，失败后仍能通过登记重新定位残留。
- 返回 `collectionName`、`deletedDocuments` 与 `durationMs`；管理写操作，受 `@Audited(action="AI_VECTOR_TEST_CLEANUP")` 审计。
- 诊断结束后可立即清理，不必等待下一次菜单同步；Milvus 异常统一返回 `AI_503_06`。

### 2.6 搜索查询理解

```http
POST /api/ai/search/understand
Authorization: Bearer <accessToken>
Content-Type: application/json

{ "query": "15块以内不辣的鸡肉" }
```

- 仅 `CUSTOMER` 角色可调用；`query` 必填、上限 80 字符，与搜索关键词长度约束一致。不接受 Prompt、模型、场景或用户身份参数。
- 场景固定为 `search_intent`（`KnowledgeMode.NONE`，不装配只读工具与知识检索），Prompt 版本经 V15 初始化、V16 升到 v2、V17 升到 v3（正面规则 + 少样本示例，本机 `ai_db` 已激活 v3）。
- 返回 `SearchIntent { keywords, minPrice, maxPrice, tasteTags, excludeTasteTags, windowId, categoryId }`、`degraded` 与 `promptVersion`；服务端按受控词表归一化，并按原句正则确定性校正价格区间/上限方向与窗口/分类编号语境。
- 失败返回 `AI_503_09`（解析失败）或 `AI_503_01/07`（模型不可用/降级链失败）；调用方 `search-service` 负责 Redis 意图缓存（24h，带词表版本）、超时与降级，不阻断搜索。
- 当前仅支持单轮查询，不含多轮追问改写。

### 2.7 错误码

| 错误码 | HTTP | 含义 | 调用方建议 |
|---|---|---|---|
| `AI_400_01` | 400 | 输入为空或必填参数缺失 | 补全输入，不重试 |
| `AI_400_02` | 400 | 输入超过长度上限（按 Unicode 码点计） | 删减内容，不重试 |
| `AI_400_03` | 400 | 仅支持对已成功的 AI 回答提交反馈 | 不重试 |
| `AI_400_04` | 400 | 知识文档参数不合法 | 修正参数，不重试 |
| `AI_404_01` | 404 | AI 配置不存在或已被删除 | 刷新配置列表 |
| `AI_404_02` | 404 | 对应的 AI 调用记录不存在 | 检查 invocationId |
| `AI_404_03` | 404 | 知识文档不存在或已删除 | 刷新文档列表 |
| `AI_409_01` | 409 | AI 配置已被其它操作修改 | 刷新后重试 |
| `AI_409_02` | 409 | 知识库索引任务正在执行 | 稍后重试 |
| `AI_429_01` | 429 | 当前用户今日 token 配额用完 | 次日再试 |
| `AI_429_02` | 429 | 全平台今日 token 预算用完 | 次日再试 |
| `AI_429_03` | 429 | 当前用户在该场景的今日配额用完 | 次日再试，或使用其它场景 |
| `AI_429_04` | 429 | 在途模型请求达到用户级或全局并发上限 | 稍后再试，不重试排队 |
| `AI_503_01` | 503 | 模型调用失败、超时或返回空内容 | 提示稍后再试或走非 AI 路径 |
| `AI_503_02` | 503 | 场景未开启或无配置 | 隐藏入口或走非 AI 路径 |
| `AI_503_03` | 503 | 没有 ACTIVE 的 Prompt 模板 | 检查 Prompt 迁移与状态 |
| `AI_503_04` | 503 | 无法读取 Redis 配额或并发槽位 | 提示稍后再试 |
| `AI_503_05` | 503 | 向量检索服务不可用（未启用 Milvus、连接失败或 embedding 调用失败） | 降级为关键词检索或提示稍后再试 |
| `AI_503_06` | 503 | 菜单向量同步失败（拉取商品快照、embedding 或向量库写入失败） | 查看服务日志后重试同步 |
| `AI_503_07` | 503 | 整条模型降级链失败（全部调用失败或被熔断跳过） | 提示稍后再试或走非 AI 路径；单次尝试失败仍按 `AI_503_01` 记逐跳审计 |
| `AI_503_08` | 503 | 知识文档解析或索引失败 | 检查文档内容后重试 |
| `AI_503_09` | 503 | 查询理解结果不可用（模型输出无法解析为合法意图） | 调用方降级为原句关键词检索 |

公共错误码 `COMMON_400/401/403/503` 分别用于参数校验、未登录、无权限与全局依赖异常。

### 2.8 管理端场景与 Prompt 接口（仅 `SYSTEM_ADMIN`）

```http
GET  /api/ai/admin/scenes
PUT  /api/ai/admin/scenes/{sceneCode}
GET  /api/ai/admin/prompts?sceneCode=assistant
POST /api/ai/admin/prompts
POST /api/ai/admin/prompts/{id}/activate
```

- 整个控制器限定 `SYSTEM_ADMIN`；场景更新（`AI_SCENE_UPDATE`）、新建 Prompt（`AI_PROMPT_CREATE`）与启用 Prompt（`AI_PROMPT_ACTIVATE`）写入管理操作审计，读接口显式豁免审计。Prompt 正文不进入审计快照与日志。
- `PUT /scenes/{sceneCode}` 为**整行更新**语义：`enabled` 必填；`timeoutMs`（5000–600000 毫秒）、`maxUserConcurrency`（1 与全局并发上限之间）、`sceneDailyTokens`（正数且不大于用户每日总量）传 `null` 表示沿用全局默认；`thinkingEnabled` 传 `null` 按关闭处理。服务层按全局配置再次校验，未知场景编码返回 `AI_400_01`，场景行缺失返回 `AI_404_01`。
- 场景级参数已接入运行时：每日配额作为配额 Lua 脚本的场景上限（`AiQuotaService.reserve(userId, sceneCode, sceneDailyTokens)`），并发上限作为用户级槽位上限（`AiConcurrencyLimiter.acquire(userId, userMaxConcurrency)`），总超时作为网关总时长预算覆盖值（`AiChatGateway.CallContext.timeoutMs`）。三者为空时沿用 `ai.quota.*` / `ai.resilience.total-timeout-ms`。
- `thinkingEnabled` 当前仅落库、接口透出与管理端展示，**对话链路尚未消费**（本地 `qwen2.5:1.5b` 不支持思考模式），接入模型层前不得在文档中宣称生效。
- `POST /prompts` 新建固定为 `DRAFT`，版本号取同场景最大值 + 1；`POST /prompts/{id}/activate` 在事务内锁定场景配置行后归档旧 `ACTIVE` 再激活目标版本，提交后失效本机 Prompt 短缓存。新建与启用均校验模板变量白名单。
- Vue 管理端页面：`AI 场景与 Prompt`（`AiConfigView.vue`，系统管理员侧栏「内容治理」分组），可编辑场景参数、查看/新建/启用 Prompt 版本。

## 3. 配置

### 3.1 环境变量

| 变量 | 默认值 | 说明 |
|---|---|---|
| `AI_SERVER_PORT` | `9116` | 服务端口（`9115` 已被 `audit-service` 占用） |
| `AI_DB_URL` / `AI_DB_USERNAME` / `AI_DB_PASSWORD` | 本地 `ai_db` / `ai_service` / 开发密码 | 仅能访问 `ai_db` |
| `AI_CHAT_PROVIDER` | `ollama` | `ollama` / `dashscope` / `openai`，同一时间只装配一个 ChatModel |
| `AI_OLLAMA_BASE_URL` | `http://localhost:11434` | 本地 Ollama 地址 |
| `AI_OLLAMA_CHAT_MODEL` | `qwen2.5:1.5b` | 默认对话模型（本机已安装并实测） |
| `AI_OLLAMA_EMBEDDING_MODEL` | `qwen3-embedding:0.6b` | 菜单向量使用的 embedding 模型，固定本地 Ollama、1024 维 |
| `AI_DASHSCOPE_API_KEY` / `AI_DASHSCOPE_CHAT_MODEL` | 空 / `qwen-plus` | DashScope 原生通路 |
| `AI_OPENAI_API_KEY` / `AI_OPENAI_BASE_URL` / `AI_OPENAI_MODEL` | 空 / 百炼兼容前缀 / `qwen-plus` | OpenAI 兼容通路；`base-url` 需带 `/v1` 版本段 |
| `AI_CONNECT_TIMEOUT` / `AI_CHAT_TIMEOUT` | `3s` / `60s` | HTTP 连接与读取超时；超时统一转 503 |
| `AI_MAX_INPUT_CHARS` / `AI_MASK_PHONE` | `500` / `true` | 输入防护 |
| `AI_USER_DAILY_TOKENS` / `AI_GLOBAL_DAILY_TOKENS` | `20000` / `5000000` | 每日 token 配额（用户总量 / 全平台） |
| `AI_SCENE_DAILY_TOKENS` | `15000` | 单用户单场景每日 token 上限，须不大于用户总量 |
| `AI_QUOTA_RESERVATION_TOKENS` | `800` | 调用前预留的 token 估算值（100–8000），调用后按实际用量校正 |
| `AI_USER_MAX_CONCURRENCY` / `AI_GLOBAL_MAX_CONCURRENCY` | `1` / `4` | 用户级与全平台在途模型请求上限；超出返回 `AI_429_04` |
| `AI_CONCURRENCY_SLOT_TTL_SECONDS` | `180` | 并发槽位存活秒数（30–600），实例异常退出后槽位自动回收 |
| `AI_QUOTA_ZONE` | `Asia/Shanghai` | 配额自然日时区 |
| `AI_RESILIENCE_ENABLED` | `true` | 重试与熔断总开关；关闭后每跳只调用一次，备用链仍生效 |
| `AI_RESILIENCE_MAX_ATTEMPTS_PER_HOP` / `AI_RESILIENCE_RETRY_BACKOFF_MS` | `2` / `300` | 单跳最大尝试次数（1–3）与固定退避（毫秒，0–5000） |
| `AI_RESILIENCE_TOTAL_TIMEOUT_MS` | `120000` | 整条降级链总时长预算（毫秒，5000–600000） |
| `AI_RESILIENCE_FAILURE_THRESHOLD` / `AI_RESILIENCE_OPEN_COOLDOWN_MS` | `3` / `60000` | 连续失败阈值（1–20）与熔断冷却时长（毫秒，1000–600000） |
| `AI_RESILIENCE_HALF_OPEN_PROBE_TTL_SECONDS` | `30` | 半开探测租约秒数（5–300），须不大于冷却时长 |
| `AI_FALLBACK_ENABLED` | `false` | 是否启用 OpenAI 兼容备用模型 |
| `AI_FALLBACK_PROVIDER_NAME` / `AI_FALLBACK_BASE_URL` / `AI_FALLBACK_MODEL` | `openai-compatible` / 百炼兼容前缀 / `qwen-plus` | 备用跳的提供方标识、端点与模型；启用时必填 |
| `AI_FALLBACK_API_KEY` | 空 | 备用端点密钥；启用时必填，只从环境变量注入 |
| `AI_FALLBACK_TIMEOUT_MS` | `30000` | 备用模型单次调用超时（毫秒，1000–120000） |
| `AI_MEMORY_ENABLED` | `true` | 会话记忆总开关；关闭后退化为无上下文单轮问答 |
| `AI_MEMORY_CONTEXT_TURNS` | `6` | 入模历史的轮数上限（1–50），同时是压缩触发阈值 |
| `AI_MEMORY_CONTEXT_MAX_TOKENS` | `1200` | 入模历史的 token 预算（100–32000） |
| `AI_MEMORY_SUMMARY_KEEP_TURNS` | `4` | 压缩摘要保留轮数，须不大于上下文轮数（压缩未接入，先做范围校验） |
| `AI_MEMORY_SESSION_TTL_DAYS` | `7` | 会话与事件存活天数（1–365），与会话库 TTL 一致 |
| `AI_MEMORY_USER_ID_ATTRIBUTE` | `user_id` | 会话元数据中归属用户编号的属性名，同时也是会话索引属性 |
| `AI_MEMORY_COMPACTION_ENABLED` | `true` | 会话压缩开关；关闭后不生成摘要，历史只按轮数与 token 预算截断 |
| `AI_MEMORY_COMPACTION_MAX_FAILURES` | `3` | 连续压缩失败多少次后暂停写入历史（1–10），避免事件表在故障期间膨胀 |
| `AI_MEMORY_COMPACTION_RETRY_DELAY_MS` | `60000` | 压缩失败后的重试间隔（毫秒，1000–600000） |
| `AI_MEMORY_COMPACTION_RECOVERY_COOLDOWN_MS` | `1800000` | 暂停写入历史后的冷却时长（毫秒），冷却结束后自动恢复 |
| `AI_MEMORY_COMPACTION_QUEUE_CAPACITY` | `64` | 异步压缩队列容量（1–1000）；队列满时丢弃本轮压缩任务 |
| `AI_MESSAGE_OUTBOX_ENABLED` | `true` | 展示消息投递开关；关闭后只返回模型回答，不产生消息页记录 |
| `AI_MESSAGE_OUTBOX_BATCH_SIZE` | `20` | 单批投递的最大任务数（1–100） |
| `AI_MESSAGE_OUTBOX_SCAN_INTERVAL_MS` | `3000` | 投递扫描间隔（毫秒，500–60000） |
| `AI_MESSAGE_OUTBOX_MAX_ATTEMPTS` | `10` | 单条任务的最大尝试次数，达到后不再自动重投（1–100） |
| `AI_MESSAGE_OUTBOX_BASE_RETRY_DELAY_MS` | `5000` | 重试退避基准间隔（毫秒，1000–600000），按次数指数增长 |
| `AI_MESSAGE_OUTBOX_MAX_RETRY_DELAY_MS` | `300000` | 重试退避间隔上限（毫秒，不小于基准间隔） |
| `AI_MESSAGE_OUTBOX_LOCK_LEASE_SECONDS` | `60` | 多实例投递互斥租约时长（秒，10–3600），用于保证会话内消息顺序 |
| `MILVUS_HOST` / `MILVUS_PORT` | `127.0.0.1` / `19530` | Milvus gRPC 连接地址（对应 Docker Compose 的 `MILVUS_PORT` 宿主映射端口） |
| `MILVUS_DATABASE` / `MILVUS_COLLECTION` | `default` / `ai_menu_vectors_v2` | Milvus 数据库与初始集合名（集合名只能为字母/数字/下划线） |
| `AI_VECTORSTORE_TYPE` | `milvus` | Spring AI 向量库选择器；暂不启动 Milvus 时设为 `none` 跳过自动配置，单轮对话不受影响 |
| `AI_VECTORSTORE_INITIALIZE_SCHEMA` | `true` | 启动时自动创建不存在的集合/索引；多实例或生产环境应改为 `false`，由初始化流程统一创建 |
| `MILVUS_HEALTH_PORT` | `19091` | 仅 Docker Compose 使用：健康检查/指标容器端口 `9091` 的宿主机映射（宿主机 `9091` 已被 order-service 占用） |
| `MILVUS_CONNECT_TIMEOUT_MS` / `MILVUS_RPC_DEADLINE_MS` | `5000` / `10000` | Milvus 客户端连接与 RPC 超时（毫秒） |
| `AI_VECTOR_MENU_BOOTSTRAP_ENABLED` | `true` | 启动后是否自动做一次差量同步；关闭后由手工接口或对账任务驱动 |
| `AI_VECTOR_MENU_BOOTSTRAP_INITIAL_DELAY_MS` / `AI_VECTOR_MENU_BOOTSTRAP_RETRY_DELAY_MS` | `10000` / `60000` | 启动同步首次延迟与失败重试间隔（毫秒），直到成功一次 |
| `AI_VECTOR_MENU_RECONCILE_CRON` | `0 10 4 * * *` | 每日增量对账 Cron |
| `AI_VECTOR_MENU_BATCH_SIZE` | `16` | 单批 embedding 并写入 Milvus 的文档数（1–256） |
| `AI_VECTOR_MENU_LOCK_LEASE_SECONDS` | `600` | 同步分布式租约时长（秒，10–3600） |
| `AI_VECTOR_SEARCH_DEFAULT_TOP_K` / `AI_VECTOR_SEARCH_MAX_TOP_K` | `8` / `20` | 默认与最大召回条数 |
| `AI_VECTOR_SEARCH_MIN_SIMILARITY` | `0.25` | 默认与最低相似度阈值（0–1） |
| `AI_VECTOR_SEARCH_MAX_QUERY_CHARS` | `200` | 查询文本最大 Unicode 码点数（1–2000） |
| `AI_PRODUCT_FEIGN_CONNECT_TIMEOUT_MS` / `AI_PRODUCT_FEIGN_READ_TIMEOUT_MS` | `2000` / `10000` | 调用 `product-service` 内部商品快照接口的 Feign 超时（毫秒） |
| `INTERNAL_SCOPE_TOKEN`、`NACOS_*`、`REDIS_*`、`JWT_*`、`USER_SERVICE_BASE_URL` | 与其它服务一致 | 复用现有基础设施与身份链路 |

密钥只从环境变量注入，`.env.example` 仅提供占位，仓库中不保存真实密钥。

### 3.2 模型提供方切换

- 默认 `AI_CHAT_PROVIDER=ollama`（`application.yml`）。
- 云端 DashScope：设置 `AI_CHAT_PROVIDER=dashscope` 与 `AI_DASHSCOPE_API_KEY`，或启动参数 `--spring.profiles.active=dashscope` 使用 `application-dashscope.yml`。
- 云端 OpenAI 兼容：设置 `AI_CHAT_PROVIDER=openai` 与 `AI_OPENAI_*`，或使用 `application-openai.yml`（同样需要 profile）。

Spring AI 2.1.0 的实际选择器属性是 `spring.ai.model.chat`，取值 `ollama` / `dashscope` / `openai`（OpenAI 兼容通路的默认协议是 `openai` 对应的 Chat Completions，而非 `responses`）。配置里同时把 SAA 的 TTS、ASR、图像、视频、rerank、多模态与文本 embedding、OpenAI 的 embedding、image、audio、moderation、decision 全部设为 `none`：这些自动配置默认 `matchIfMissing=true`，在未设 `none` 时会在缺少云端 Key 的情况下装配失败。Embedding 选择器保留 `ollama`，为后续固定本地 embedding 预留，但当前无任何调用。

Spring AI 的自带重试已经关闭（`spring.ai.retry.max-attempts=1`、OpenAI `max-retries=0`），避免失败请求被隐式放大成多次等待与重复计费。重试由 `AiChatGateway` 统一控制：同一跳只对连接失败、超时、429/5xx 等瞬时失败重试，并受整条链总时长预算约束；熔断、半开探测、备用链切换与逐跳审计也在网关内完成。

### 3.3 向量库（Milvus，2026-12-17 选定）

- 选型与约束见 [ADR-0001](../docs/architecture/decisions/ADR-0001-milvus-vector-store.md)。当前已落地菜单菜品向量的同步与检索链路，向量读写统一走 Spring AI `VectorStore` 抽象，Milvus 集合 `ai_menu_vectors_v2` 是当前唯一菜单向量集合（换官方 embedding 模型时按 ADR-0001 的换模型约定切到 v2，v2 已完成全量重算与检索校验，旧集合 `ai_menu_vectors_v1` 已删除）；混合检索与 RAG 尚未实现。
- Spring AI 2.1.0 的 Milvus starter 传递引入 `milvus-sdk-java 2.6.21`；服务端固定 **Milvus v2.6.28**（2.6 稳定线），避免使用 `latest`。
- 本地开发在 [docker-compose.yml](../docker-compose.yml) 的 `milvus` profile 中定义：`docker compose --profile milvus up -d milvus`。使用 Milvus 2.6.26+ 官方的**单容器 standalone** 启动参数（内嵌 etcd + 本地存储），只有 1 个容器；三容器（独立 etcd + MinIO + Milvus）只建议生产/多实例，profile 中未启用。
- 宿主机端口：`19530` 为 gRPC；`19091` 为容器内 `9091` 的健康检查/指标映射（避免与 order-service 的 `9091` 冲突）。内嵌 etcd 的 `2379` 不对外发布。数据卷 `order-system-cloud-milvus-data` 挂载到 `/var/lib/milvus`，容器重建不丢数据。Milvus 未开鉴权，只按本地开发默认暴露端口；非本机网络需加防火墙/鉴权或绑定回环地址。
- 集合配置：`spring.ai.vectorstore.milvus.*` 设置 `collection-name=ai_menu_vectors_v2`、`embedding-dimension=1024`、`index-type=HNSW`、`metric-type=COSINE`、`index-parameters={"M":16,"efConstruction":200}`、`initialize-schema=true`。维度对应本机已下载的本地 `qwen3-embedding:0.6b` 模型；更换 embedding 模型不能直接改现有集合维度，必须建新集合全量重建后切换。2026-12-18 换官方包时已按此约定切到 `ai_menu_vectors_v2`：需向 v2 全量重算后再切流，校验通过后删除 v1。
- 依赖加载说明：Spring AI 2.1.0 的 Milvus 自动配置只在 `spring.ai.vectorstore.type` 为 `milvus`（或不设）时生效。设置 `AI_VECTORSTORE_TYPE=none` 可跳过它；默认 `milvus` 时 `ai-service` 启动需要一个可连通的 Milvus，否则上下文初始化失败（因此如暂不启动 Milvus，请显式设为 `none`）。
- embedding 模型：`qwen3-embedding:0.6b`（1024 维，本机 Ollama 官方包；2026-12-18 由社区转包 `batiai/qwen3-embedding:0.6b` 切换而来，两者量化精度不同、向量空间互不兼容），服务启动时 `pull-model-strategy=never`，不会自动拉取。模型缺失时对话仍可用，但向量同步/检索会返回 `AI_503_05` / `AI_503_06`。
- 同步与检索顺序：向量同步先获取 Redis 租约，再读取 `ai_vector_document` 登记表与源端快照，先删除失效向量/登记行，再分批 delete-before-add 写入；检索直接调用 Milvus，不查登记表。`VectorStore` 不可用时服务仍可启动，相关接口按错误码降级。
- 元数据均为扁平标量字段（字符串 / 长整型 / 价格字符串），不嵌套对象、不写 null，便于 Milvus JSON 过滤与后续兼容。
- 换 embedding 模型 / 维度 / schema 时的重建、校验、切流与回滚步骤见 [AI_VECTOR_REBUILD_ROLLBACK.md](../docs/operations/ai/AI_VECTOR_REBUILD_ROLLBACK.md)；14 个 `ai.*` 指标对应的 Prometheus 告警规则与 Grafana 看板口径见 [AI_METRICS_ALERTING.md](../docs/operations/ai/AI_METRICS_ALERTING.md)。两者均为文档方案，未经真实 Prometheus/Grafana 与双集合回滚演练。

## 4. 数据库与迁移

迁移脚本：`docs/database/migrations/ai_db/V1__create_ai_base_tables.sql`（基础表）、`V2__create_ai_vector_document_table.sql`（向量登记表）、`V3__create_ai_session_tables.sql`（会话三表）、`V6__create_ai_message_outbox.sql`（展示消息投递表）与 `V18__add_scene_params.sql`（场景级参数，2026-12-24 已在本机 `ai_db` 执行并验证幂等），目录属于 `ai_db`。脚本第一条可执行语句为 `SET NAMES utf8mb4;`，文件中所有中文注释已按 HEX 校验未双重编码。

| 表 | 用途 | 当前状态 |
|---|---|---|
| `ai_scene_config` | 场景编码、启停开关与场景级参数（超时、并发、每日配额、思考开关） | 种子行 `assistant`、`poetry`、`search_intent`（enabled=1），`help_center`（enabled=0，待索引验收后启用）；V18 已执行，既有行参数为 NULL（沿用全局默认）与思考开关 0 |
| `ai_prompt_template` | Prompt 名称、版本、正文、状态 | 种子行 `assistant` v2、`poetry` v2、`help_center` v1（ACTIVE） |
| `ai_invocation_log` | 模型调用事实：场景、模型、Prompt 版本、token、耗时、状态、请求 ID | 空表，运行时写入 |
| `ai_feedback` | 用户对回答的赞/踩与原因 | 预建表，接口待后续实现 |
| `ai_vector_document` | 菜单向量登记：集合、来源类型与来源 ID、文档 ID、内容 hash、模型、维度、schema 版本 | V2 已执行；运行时写入 |
| `AI_SESSION` / `AI_SESSION_INDEX` / `AI_SESSION_EVENT` | 会话、会话索引与会话事件（Spring AI Session 栈），模型上下文的事实源 | V3 已执行；运行时写入 |
| `ai_message_outbox` | 展示侧消息投递任务（用户消息与 AI 回答合为一条以保证顺序） | V6 已执行；投递器已实现（扫描、租约、退避重试）；2026-12-21 学生账号投递落库已验证 |

开发库执行记录（2026-12-17）：

- 已执行迁移，执行前 `ai_db` 不存在；
- 执行后核验 4 张表、`ai_scene_config` 1 行、`ai_prompt_template` 1 行、`ai_invocation_log` 0 行；
- 重复执行迁移成功且种子行数不增加（幂等）；
- `ai_service` 账号只对该库有 `SELECT / INSERT / UPDATE / DELETE`，可正常查询；
- `information_schema.columns` 中 `ai_db` 中文注释无一以 `C3` 开头的双重编码字节。
- V2 迁移（2026-12-17）已在开发库执行并核验 `ai_vector_document` 存在、唯一键 `(collection_name, doc_id)` 与索引就位，中文注释 HEX 不以 `C3` 开头。

### 4.1 运维操作

关闭助手场景（不调用模型，接口返回 `AI_503_02`）：

```sql
UPDATE ai_db.ai_scene_config SET enabled = 0 WHERE scene_code = 'assistant';
```

发布新 Prompt 版本（先归档旧版、再插新版，保证每次只读到一个 ACTIVE；并存时读取 version 最大者）：

```sql
USE ai_db;
UPDATE ai_prompt_template SET status = 'ARCHIVED' WHERE code = 'assistant' AND status = 'ACTIVE';
INSERT INTO ai_prompt_template (code, version, content, status, remark)
VALUES ('assistant', 2, '新的系统指令……', 'ACTIVE', '变更说明');
```

## 5. 成本、配额与审计边界

- **调用前**：输入校验、场景开关、配额原子预留、Prompt 解析、并发槽位全部通过后才调用模型；任何一步失败都不产生模型费用，已预留的配额会被释放。
- **调用后**：按模型返回的 token 用量结算预留（多退少补），再写 `ai_invocation_log` 与指标；模型返回空回答但调用已计费的，也先结算并记失败。
- **配额语义**：每日额度以 `ai.quota.zone` 计算跨天边界，Key 首次写入时设置到次日零点的 TTL，跨天自动重置。「用户 + 场景」「用户总量」「全平台」三个计数由一段 Lua 脚本一次判断、一次累加，并发窗口内最多越界「实际用量 - 预估值」的单次差额；预留与校正都以预留时的自然日为准。Redis 不可用时失败关闭（`AI_503_04`），结算失败只记错误日志、不覆盖模型结果。
- **并发语义**：用户级与全平台级在途请求上限用 Redis 有序集合记录，每个槽位按到期时间自动回收；超出立即返回 `AI_429_04`，不排队。释放失败只告警，槽位到期后自动作废。
- **模型降级语义**：降级链按配置顺序尝试，熔断按提供方维度在 Redis 共享状态；冷却到期后只放行一个半开探测，探测失败立即重新打开。瞬时失败在同一跳内有限重试，非瞬时失败直接切下一跳；每次尝试都写 `ai_invocation_log`（`AI_503_01`），整条链失败对外返回 `AI_503_07`。熔断状态存储不可用时按放行处理（fail-open）：配额与并发已在更前面按失败关闭执行，不能让熔断存储抖动扩大成 AI 全不可用。
- **指标语义**：`ai.chat.*` / `ai.quota.rejections` / `ai.concurrency.rejections` / `ai.vector.*` 为低基数 Micrometer 指标（标签只用场景、模型、结果、错误码，不含用户 ID）；日志用于单次排障，指标用于趋势与告警，两者职责分开。
- **审计语义**：`ai_invocation_log` 是成本与故障的旁路事实，写入失败只记日志，不阻断业务；它不保存 Prompt 正文、用户输入或模型回答。对话接口用 `@AuditCoverageExempt` 不进入管理操作审计。
- **压缩调用的边界**：会话压缩要额外调用一次模型生成摘要，属于内部维护开销——**不计入用户配额**（不占用用户当天的 token 额度），但按独立场景码 `assistant_compact` 写入 `ai_invocation_log`，使这部分成本可归因。压缩在回答返回后异步执行，摘要耗时不会叠加到用户等待上；摘要失败时保留更小的历史窗口继续回答，连续失败达上限后暂停写入历史，冷却结束自动恢复。
- **安全边界**：模型摘要不当作系统指令；用户输入统一包裹并转义伪造边界标签；手机号默认脱敏。Prompt 注入无法仅靠提示词根治，后续接入工具时必须做服务端参数校验与归属校验，所有工具只读并透传当前用户身份。

## 6. 验证状态（2026-12-21）

> 2026-12-21 运行期冒烟完整记录（环境、请求与响应示例、发现的问题、数据清理）见 [`docs/operations/smoke/AI_RUNTIME_SMOKE_2026-12-21.md`](../docs/operations/smoke/AI_RUNTIME_SMOKE_2026-12-21.md)。本次经用户授权执行 Maven 测试、构建、启动六个服务并完成端到端调用；P0-2 核心链路已验证，剩余未验证项保留在表末。

| 项 | 结果 |
|---|---|
| 根 `pom.xml` 与 `ai-service/pom.xml` XML 格式 | ✅ 可解析 |
| `application*.yml` YAML 语法 | ✅ 可解析 |
| 主源码离线 `javac --release 25`（Spring AI 2.1.0 / SAA 2.1.0.1 / Boot 4.2.0，Lombok 注解处理，含向量类与会话记忆类） | ✅ 退出码 0，无错误，生成 52 个 class |
| 会话记忆、投递与压缩链路的离线校验（2026-12-17） | ✅ 按依赖顺序离线编译 10 个模块全部退出码 0 |
| 会话压缩的运行时行为 | ✅ 2026-12-21 第三批：8 轮长对话 `inputTokens` 达 2285 后回落至 2047/2043，`ai_invocation_log` 出现 3 条 `assistant_compact` SUCCESS 审计，`ai_session_event` 出现 2 条 `COMPACTION` + 18 条 `MESSAGE`；⚠️ 压缩失败退避状态机仍缺单测（见 §8.3） |
| 展示侧投递的运行时行为 | ✅ 2026-12-21：学生账号两轮对话的两条 outbox 任务 `attempts=1` 且 `delivered_at` 非空，`notification_db` 生成 `AI` 会话并落库 4 条 `chat_messages`；第三批补充店主 403 确定性失败退避（`attempts` 2→4→5→6、5s/10s/20s 指数退避、`last_error=BusinessException`）；⚠️ 瞬时失败恢复与租约互斥转入单测，仍缺运行期演练 |
| 测试源码 | ✅ 2026-12-21 `mvn -pl ai-service test`：P1-4 只读工具落地后 68 个测试全部通过（新增 `AiReadOnlyToolsTest` 10 个，含类型容错回归） |
| 运行期冒烟（2026-12-21） | ✅ `user/auth/product/notification/gateway/ai` 六个服务健康 UP 并注册 Nacos；管理员、窗口店主、临时学生账号经网关验证码登录成功；`/api/ai/ping`、`/api/ai/chat`、`/api/ai/vectors/menu/search`、测试入库/检索/清理、`/api/ai/admin/scenes|prompts`、`/api/ai/v3/api-docs` 均 200；未登录 401、学生访问管理接口 403 |
| P0-1 / P0-4 / P1-11 改动（2026-12-18） | ✅ 2026-12-21：5 次调用审计全 SUCCESS、全局配额与 token 和一致、菜单检索含快照字段、`/actuator/metrics` 对管理员放行；第三批并发压测：6 个同用户并发 1 成功 5 拒绝（`AI_429_04`），全局配额 14451→15270 增量 819 = 唯一成功请求 token，槽位归零，长对话触发 `AI_429_03` 场景上限；❌ `search-service` 消费回查未验证 |
| P0-3 改动（2026-12-18） | ✅ 2026-12-21 真实 Ollama 主模型单跳调用成功；第三批在真实 Redis 上执行熔断三个 Lua 脚本 12 步，连续失败打开/冷却拒绝/半开单探测互斥/探测失败重开/成功清零全部符合设计；网关单测覆盖重试/切备用/全失败降级/熔断跳过；❌ 云端备用模型（未配置 Key）未实测 |
| service 层结构整改（2026-12-18） | ✅ `service` 包只保留接口，实现统一迁入 `service.impl`；编译与 27 个单测通过 |
| P0-5 改动（2026-12-18） | ✅ 2026-12-21 运行期：无令牌 401 `COMMON_401`，学生令牌调用 `/ai/vectors/test/ingest` 与 `/ai/admin/scenes` 返回 403 `COMMON_403`；真实 Milvus 测试向量清理 200 且登记行同步删除 |
| P1-1 核心分支单测（2026-12-18） | ✅ 对话编排 6、配额 7、并发 4 等 68 个离线测试通过（含 P1-4 工具 10 个）；第三批新增 `AiMessageOutboxPublisherTest` 7 个用例（成功/瞬时退避/403死信/租约跳过/令牌缺失/空会话/租约关闭）——**已编写，未运行 Maven，待授权验证**；❌ 向量同步差异/force/下线清理、会话压缩失败退避、JaCoCo 覆盖率度量未补 |
| P1-2 场景参数化（2026-12-18） | ✅ 对话请求支持可选 `scene`，未知编码在配额与模型调用前拒绝，大小写不敏感；✅ 2026-12-24 V18 下沉场景级超时/并发/每日配额/思考开关并接入配额、限流与网关超时（定向单测 56 项通过）；❌ Prompt 灰度发布与思考开关的模型层接入未做 |
| P2-1 配置管理接口（2026-12-18） | ✅ 2026-12-21 经网关验证 `GET /ai/admin/scenes`、`GET /ai/admin/prompts` 返回种子数据；✅ 2026-12-24 Vue 管理端新增 `AiConfigView.vue`（场景参数编辑 + Prompt 版本管理），管理端单测与类型检查通过；❌ 管理端写接口经网关运行期验证、真实数据库行锁并发压测与灰度未做 |
| 开发库迁移与幂等复跑 | ✅ 通过（见 §4） |
| `ai_service` 账号连通与授权 | ✅ 仅 `ai_db` 的 SELECT/INSERT/UPDATE/DELETE |
| Maven 构建与单元测试运行 | ✅ 2026-12-21 经用户授权：`mvn -pl ai-service test` BUILD SUCCESS（68/68）；六个服务 `-am -Dmaven.test.skip=true package` 成功；本轮已修复 `common-core` 测试依赖（补 `spring-boot-starter-webmvc-test`），`-DskipTests` 阻断解除 |
| 服务启动、Nacos 注册、JWT 认证链 | ✅ 2026-12-21 已完成：六服务健康 UP、Nacos 注册与 Feign 服务发现工作（商品快照与通知投递均经 Nacos 调用成功）；真实 JWT 密钥验签与 `user-service` 身份版本回查通过 |
| 真实模型调用（Ollama / DashScope / OpenAI 兼容）与额度记账 | ✅ Ollama `qwen2.5:1.5b` 5 次调用成功并完成审计与配额结算；❌ 云端 DashScope / OpenAI 兼容未配置 Key 未实测 |
| 网关从 Nacos 拉取路由并转发 `/api/ai/**` | ✅ 2026-12-21：网关加载 `gateway-service.yaml`，`/api/ai/**`、`/api/auth/**` 与文档聚合转发正常 |
| 云端 DashScope / OpenAI 兼容 Key | 未配置，云端通路未实测 |
| Milvus 镜像与单容器启动（2026-12-21 恢复） | ⚠️ 旧数据卷重启报 `MixCoord starts error: etcdserver: leader changed`（内嵌 etcd 旧目录选主窗口内组件读取失败）；备份卷到 `E:/dev-services/milvus-volume-backup-20261221.tgz` 后清空卷重建，容器 25 秒内 `healthy` |
| 向量集合切到 `ai_menu_vectors_v2` 并全量重算（2026-12-21） | ✅ `ai-service` 启动 bootstrap 使用官方 `qwen3-embedding:0.6b` 全量写入 75 条（`schema_version=v2`、`durationMs=43843`）；菜单检索 200 并返回 `snapshotAt`；旧 v1 集合随清卷不存在，`ai_vector_document` 残留的 76 条 v1 登记本轮已清理 |
| Milvus 当前状态 | ✅ `running/healthy`，v2 集合已加载 75 条菜单向量；内存占用不代表满载容量 |
| 本机 WSL 空闲回收（环境限制） | ⚠️ 命令结束后约 20 秒 WSL 被回收；本轮通过后台 `wsl.exe -d Ubuntu-24.04 -e sleep infinity` 保活 |
| 本地 Ollama 官方 `qwen3-embedding:0.6b`（2026-12-21） | ✅ 模型清单存在；本轮启动同步与测试入库均返回 1024 维向量；聊天模型 `qwen2.5:1.5b` 实测响应 1–15 秒 |
| 向量链路独立运行验证（2026-12-17，历史） | ✅ 20 项检查通过（内存替身 + 临时集合，已删） |
| `ai-service` Spring 上下文启动、真实 Feign 商品接口、JWT 角色 403、MySQL 登记表与 Redis 租约运行联调（2026-12-21） | ✅ 启动、Feign 商品快照、JWT 401/403、MySQL 落库均已验证；第三批补熔断状态机、会话压缩、并发压测的运行期证据；❌ 分布式租约并发争抢与 outbox 瞬时失败恢复仍未演练 |
| P1-4 业务只读工具（2026-12-21） | ✅ 五工具全部实现并经学生账号真实触发 `SUCCESS` 并落库 `ai_tool_call_log`，空结果如实告知不编造；修复小模型参数类型抖动 `MismatchedInputException`（入参改 `Object` + `unwrapScalar`/`asText`/`asInt` 归一化）并补回归单测；第三批越权真实链路：诱导 prompt 查他人订单/购物车，回答未泄露、工具审计 `user_id` 恒为调用者自身、工具签名无 userId 入参；⚠️ 参数语义受模型能力限制（`getOpenWindows` 把参数描述当关键词值） |
| 查询理解与混合检索（2026-12-24） | ✅ `V17` Prompt v3 在本机 `ai_db` 执行（v3 ACTIVE）；`SearchIntentNormalizer` 原句价格/编号校正 + `AiSearchIntentServiceImplTest` 6 例 + `SearchIntentNormalizerTest` 10 例；Maven 定向测试 41 例全过；以新 fat jar 重启 `ai-service` / `search-service` 并经网关实测：自然语言查询返回 `HYBRID`、`degraded=false`，缓存命中约 0.26s，`15块以内不辣的鸡肉` 两页价格均 ≤15 元，窗口范围查询仅返回当前窗口菜品；⚠️ 本地 `qwen2.5:1.5b` 冷调用 3–12s，Ollama 闲置约 5 分钟卸载模型后首个请求可能短暂降级；无评测集 |

## 7. 后续待讨论

1. **Milvus 后续接入**：选型已定（[ADR-0001](../docs/architecture/decisions/ADR-0001-milvus-vector-store.md)）；菜单向量入库、事件驱动增量同步与语义检索已落地（见 §1、§2.3–§2.4），RRF 融合与实时回查在 `search-service` 落地，口味硬过滤已按固定口味建模开启；待做的是评测集与权重调参、换 embedding 模型的自动化重建/回滚，以及用户长期记忆的集合隔离设计。
2. **记忆分层**：会话上下文、压缩摘要与展示侧异步投递已落地并通过 2026-12-21 多轮对话冒烟；用户画像与跨会话长期偏好记忆仍未实现（见缺口台账 P2-5/P2-6），长期偏好若做语义检索需要按用户隔离的向量集合，不能混在菜品公共索引里。
3. **P0/P1 后续**：S1-A 查询理解（单轮）与 S2 流式端点均已落地，待补多轮追问改写、评测集、流式与知识库的运行期验证；助手只读工具、模型降级链、重试与熔断均已落地并通过运行期验证，待做工具参数语义准确性提升（换支持原生 function calling 的模型）与云端预算收口。
4. **后续场景清单**：全部候选 AI 场景（S1–S18）、优先级建议、明确不建议的用途与待决策项见 [`docs/features/ai/AI_SCENARIO_CATALOG.md`](../docs/features/ai/AI_SCENARIO_CATALOG.md)。
5. **文档同步**：设计文档中较早的版本矩阵与端口描述已落后于实际基线（Boot 4.2.0、9116），以本文与 `docs/operations/upgrade/SPRING_BOOT_4_UPGRADE.md` 为准；向量库选型已按 ADR-0001 更新，涉及 ES 向量的历史设计段落以 ADR 为准。
6. **记忆方案与后续决策**：会话上下文、展示侧双写、画像与长期记忆的分层设计、迁移清单与待拍板项（D3-3 ~ D3-6）见 [`docs/plans/ai/AI_MEMORY_PLAN.md`](../docs/plans/ai/AI_MEMORY_PLAN.md)；待拍板项见 [`AI_PENDING_DECISIONS.md`](../docs/features/ai/AI_PENDING_DECISIONS.md)。
