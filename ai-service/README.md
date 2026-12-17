# ai-service

校园食堂点餐系统的独立 AI 基础能力服务：统一装配 Spring AI 2.1.0 的聊天模型通路，提供场景开关、版本化 Prompt、输入防护、token 配额与模型调用审计；并通过本地 Ollama embedding + Milvus 提供菜单菜品的向量入库与语义检索。当前落地的是 **P0-1 骨架 + 菜单向量入库/检索链路**：对话仍为无工具、单轮、非流式基础链路，语义检索只返回候选菜品。

> AI 是增强层，不是业务判据层：当前不调用任何业务写接口，也不把模型输出当作金额、库存、订单状态、优惠资格或退款额度的事实来源。业务浏览、下单、支付不依赖本服务可用性。

## 1. 已落地范围

| 能力 | 状态 | 说明 |
|---|---|---|
| 独立 Maven 模块与启动入口 | ✅ | 端口 `9116`，注册 Nacos 服务名 `ai-service` |
| 无状态 JWT 资源服务器 | ✅ | 复用 `auth-service` 的 RSA 公钥、Redis 注销黑名单与 `JwtUserIdentity` 内部身份解析 |
| 三模型通路装配 | ✅ | Ollama（默认）/ SAA DashScope / OpenAI 兼容协议，由 `AI_CHAT_PROVIDER` 单选项切换 |
| `POST /api/ai/chat` 单轮对话 | ✅ | 输入防护 → 场景开关 → 配额预检 → Prompt 版本 → 模型调用 → token 回写 → 调用审计 |
| 会话上下文（L1 会话记忆） | ✅ | 会话表 `AI_SESSION` / `AI_SESSION_INDEX` / `AI_SESSION_EVENT` 已建；Spring AI Session 栈由本服务显式装配；请求带 `conversationId` 即按轮数与 token 预算装载历史。会话不可用时降级为无上下文，不影响回答 |
| 会话压缩与摘要 | ✅ | 轮数超 `context-turns` 或 token 超 `context-max-tokens` 即触发：窗口内保留最近 `summary-keep-turns` 轮原文，更早的对话由模型折成会话内合成摘要。压缩在回答返回后异步执行，不计入用户配额，按 `assistant_compact` 场景码单独记审计 |
| 展示侧消息通道 | ✅ | 回答生成后写入 `ai_db.ai_message_outbox`（一条任务含用户消息与 AI 回答），投递器定时扫描并送到通知侧 `/internal/chat/ai-turn` 落库；前端用 HTTP 响应渲染，消息页是异步补齐后的收敛结果 |
| 输入防护 | ✅ | 长度上限（按 Unicode 码点）、手机号掩码、`<user_input>` 数据边界与固定安全说明 |
| 场景开关 | ✅ | `ai_scene_config.enabled`；关闭后直接 503，不调用模型 |
| Prompt 版本化 | ✅ | `ai_prompt_template`，按 `status=ACTIVE` 且 `version` 最大者读取，版本号写入调用日志 |
| token 配额 | ✅ | 用户级 + 全平台级每日 token 上限，Redis 自然日计数 |
| 模型调用审计 | ✅ | `ai_invocation_log`，成功/失败都记；不保存 Prompt 正文、用户输入和模型回答 |
| 网关路由与接口文档 | ✅ | `docs/nacos/gateway-service.yaml` 增加 `/api/ai/**` 与 `ai-service-docs` |
| 数据库迁移 | ✅ | `docs/database/migrations/ai_db/V1__create_ai_base_tables.sql`，已在开发库执行并复跑幂等 |
| Milvus 向量库接入 | ✅ | 2026-12-17 选定 **Milvus**；引入 `spring-ai-starter-vector-store-milvus`，集合 `ai_menu_vectors_v1`（1024 维、HNSW、COSINE） |
| 菜单向量入库 | ✅ | `POST /api/ai/vectors/menu/sync?force=false`：从 `product-service` 内部接口拉取可检索商品快照，调用本地 Ollama `batiai/qwen3-embedding:0.6b` 生成 1024 维向量，按内容 hash 差量写入 Milvus；登记表 `ai_vector_document` 支撑幂等、清理下线菜品与失败重试 |
| 菜单语义检索 | ✅ | `POST /api/ai/vectors/menu/search`：COSINE 相似度召回，支持 `windowId` / `restaurantId` / `categoryId` 过滤与 `minSimilarity`、`topK` 阈值；只读，结果仅作候选 |
| 单条测试入库 | ✅ | `POST /api/ai/vectors/test/ingest`：不依赖商品服务，直接按请求文本调用 Ollama embedding 并写入 Milvus，用于单独验证向量链路；来源类型 `test_ingest`，不进入菜单检索 |
| 测试向量检索 | ✅ | `POST /api/ai/vectors/test/search`：与测试入库配套，只检索 `test_ingest` 来源文档，用于验证写入后能被语义命中；只读、管理员角色 |
| 向量同步定时任务 | ✅ | 启动后差量同步一次（失败按间隔重试，直到成功一次），默认每天 `04:10` 增量对账；Redis 分布式租约防止多实例并发同步 |

### 1.1 当前明确未实现

> 完整的缺口台账（按 P0 → P1 → P2 编号，共 22 项，含现状代码位置、影响、建议方案、验收标准与推进顺序）见 [`docs/features/ai/AI_CAPABILITY_GAPS.md`](../docs/features/ai/AI_CAPABILITY_GAPS.md)。以下只列与本服务代码直接相关的部分。

- **混合检索与 RAG 未实现**：当前只有菜单菜品的向量入库与纯向量语义召回；还没有 BM25 + 向量融合（RRF）、评测集、S13 帮助文档 RAG、S6 相似工单检索，也没有用户隔离的长期记忆。设计文档中原「用 ES 做向量库」的方案已被 [ADR-0001](../docs/architecture/decisions/ADR-0001-milvus-vector-store.md) 取代，ES 只保留关键词检索。
- **向量同步未做事件驱动**：依赖启动同步 + 每日对账 + 手动强制同步；商品变更 Outbox 触发实时重算尚未接入。
- **会话清理与「清空历史」入口未实现**：会话与事件靠 TTL 到期清理，但还没有清理任务，也没有用户侧主动清空入口（D3-6）。
- **画像（L2）与跨会话长期记忆（L3）未实现**：当前只有会话上下文与压缩摘要，没有用户画像与长期偏好记忆。
- **展示侧消息是异步补齐的**：AI 回答先走 HTTP 响应渲染，消息页里的记录由投递任务异步落库，存在秒级窗口；投递失败按退避重试，超过上限转死信并告警，需要人工排查或重投。
- **业务工具未实现**：没有 `@Tool`、没有 Feign 客户端、没有任何写业务数据的能力；模型回答不会引用实时菜品/订单数据。
- **流式输出未实现**：当前同步 `call()`；SSE / WebSocket 增量推送留给后续场景。
- **备用模型自动降级链未实现**：全局只装配一个 `ChatModel`，主模型不可用时直接返回 503；调用方应退回非 AI 路径。
- **Prompt / 场景的后台管理接口未实现**：当前由迁移脚本或运维 SQL 维护；对应管理写接口尚未设计。
- **反馈接口未实现**：`ai_feedback` 表已预建，但暂无 `/feedback` 接口与汇总任务。
- **角色控制仅覆盖向量写接口及测试接口**：`/ai/vectors/menu/sync` 与 `/ai/vectors/test/**` 通过 `@PreAuthorize` 限制 `SYSTEM_ADMIN` / `GENERAL_MANAGER`，写接口写入管理操作审计，测试检索只读豁免审计；`/ai/chat` 与 `/ai/vectors/menu/search` 仍只要求已认证用户。

## 2. 接口

网关统一前缀 `/api`，经网关访问需携带 `Authorization: Bearer <accessToken>`；服务直连时路径不含 `/api`。除 `/ai/ping`、健康检查与接口文档外，全部端点要求认证。

### 2.1 存活探测

```http
GET /api/ai/ping
```

返回固定运行提示 `{"code":"COMMON_000","message":"操作成功","data":"ai service is running!"}`。该接口不访问数据库、Redis 或模型，不能代表模型链路可用。

### 2.2 助手单轮对话

```http
POST /api/ai/chat
Authorization: Bearer <accessToken>
Content-Type: application/json

{ "message": "今天食堂有什么清淡不辣的推荐？", "conversationId": "上一次响应返回的 36 位 UUID" }
```

- `message` 必填，静态校验上限 4000 字符；实际放行还受 `ai.guard.max-input-chars`（默认 500）约束。
- `conversationId` 可选，必须是 36 位 UUID：为空时服务端生成一个；带值时先校验会话归属，不属于本人直接拒绝（`COMMON_403`），不会读到他人历史。它同时是会话标识与展示会话的关联键，客户端原样回传即可延续上下文。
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

### 2.3 菜单向量同步

```http
POST /api/ai/vectors/menu/sync?force=false
Authorization: Bearer <accessToken>  // 角色须为 SYSTEM_ADMIN 或 GENERAL_MANAGER
```

- 从 `product-service` 内部接口 `GET /internal/products/search/windows`、`GET /internal/products/search/windows/{windowId}/documents` 拉取可检索商品快照，请求头透传 `internal.scope.token`。
- 文档 ID 为 `menu:{productId}`；向量文本由菜品名、分类、档口、餐厅、餐厅位置、菜品描述拼接，元数据写入 `productId`、`windowId`、`restaurantId`、`categoryId`、价格、图片、来源与内容 hash 等扁平字段。
- 默认差量：只有 `contentHash`、`embeddingModel`、`embeddingDimension` 或 `schemaVersion` 变化才重算；`force=true` 强制全部重算。源端已不存在的文档会先从 Milvus 删除，再清理登记表。
- 幂等与失败行为：Milvus 不支持 upsert，写入前先删除旧向量；每条登记行在写入前先移除，任一步失败后下次同步会把它当作待重建文档重试。全流程持有 Redis 租约 `scheduler:lock:ai-vector-menu-sync`，并发手工触发返回 409（`COMMON_409`），定时任务遇到租约占用直接跳过。
- 同步接口是管理写操作，受 `@Audited(action="AI_VECTOR_MENU_SYNC")` 审计。

成功响应（示意）：

```json
{
  "code": "COMMON_000",
  "message": "操作成功",
  "data": {
    "collectionName": "ai_menu_vectors_v1",
    "embeddingModel": "batiai/qwen3-embedding:0.6b",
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
- 只读查询，带 `@AuditCoverageExempt` 不写管理操作审计。结果中的名称、价格、位置是入库时快照，不能作为实时价格、库存、上下架或优惠资格依据；调用方需以业务服务查询结果为准。
- 返回 `hits` 按相似度降序，每条 `score` 为 COSINE 相似度（0–1）。向量库未装配、Milvus 或 embedding 不可用时返回 `AI_503_05`。

### 2.5 单条测试入库与测试检索

测试入库：

```http
POST /api/ai/vectors/test/ingest
Authorization: Bearer <accessToken>  // 角色须为 SYSTEM_ADMIN 或 GENERAL_MANAGER
Content-Type: application/json

{ "title": "链路测试", "content": "这是一条测试菜品向量，用于验证 Ollama embedding 与 Milvus 入库。" }
```

- 不读取 `product-service` 快照、不依赖 `internal.scope.token`，直接调用当前配置的本地 Ollama embedding 写入 Milvus，适合单独排查向量链路。
- 每次生成独立主键 `t:<32 位十六进制>` 与来源类型 `test_ingest`，不会覆盖 `menu:{productId}` 菜品向量，也不会出现在菜单语义检索结果中；下一次菜单向量同步会把它当作过期登记清理。
- `content` 必填，按 Unicode 码点不超过 2000 字符；`title` 可选，不超过 100 字符。写入使用 `delete-before-add` 顺序并同步登记 `ai_vector_document`，任一步失败统一返回 `AI_503_06` 并记录服务端日志。
- 管理写操作，受 `@Audited(action="AI_VECTOR_TEST_INGEST")` 审计。

成功响应（示意）：

```json
{
  "code": "COMMON_000",
  "message": "操作成功",
  "data": {
    "collectionName": "ai_menu_vectors_v1",
    "docId": "t:9f2c4d7e8a1b4c6d9e0f1a2b3c4d5e6f",
    "sourceType": "test_ingest",
    "embeddingModel": "batiai/qwen3-embedding:0.6b",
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

### 2.6 错误码

| 错误码 | HTTP | 含义 | 调用方建议 |
|---|---|---|---|
| `AI_400_01` | 400 | 输入为空或超过长度限制 | 修改输入，不重试 |
| `AI_429_01` | 429 | 当前用户今日 token 配额用完 | 次日再试 |
| `AI_429_02` | 429 | 全平台今日 token 预算用完 | 次日再试 |
| `AI_503_01` | 503 | 模型调用失败、超时或返回空内容 | 提示稍后再试或走非 AI 路径 |
| `AI_503_02` | 503 | 场景未开启或无配置 | 隐藏入口或走非 AI 路径 |
| `AI_503_03` | 503 | 没有 ACTIVE 的 Prompt 模板 | 检查 Prompt 迁移与状态 |
| `AI_503_04` | 503 | 无法读取 Redis 配额 | 提示稍后再试 |
| `AI_503_05` | 503 | 向量检索服务不可用（未启用 Milvus、连接失败或 embedding 调用失败） | 降级为关键词检索或提示稍后再试 |
| `AI_503_06` | 503 | 菜单向量同步失败（拉取商品快照、embedding 或向量库写入失败） | 查看服务日志后重试同步 |

公共错误码 `COMMON_400/401/403/503` 分别用于参数校验、未登录、无权限与全局依赖异常。

## 3. 配置

### 3.1 环境变量

| 变量 | 默认值 | 说明 |
|---|---|---|
| `AI_SERVER_PORT` | `9116` | 服务端口（`9115` 已被 `audit-service` 占用） |
| `AI_DB_URL` / `AI_DB_USERNAME` / `AI_DB_PASSWORD` | 本地 `ai_db` / `ai_service` / 开发密码 | 仅能访问 `ai_db` |
| `AI_CHAT_PROVIDER` | `ollama` | `ollama` / `dashscope` / `openai`，同一时间只装配一个 ChatModel |
| `AI_OLLAMA_BASE_URL` | `http://localhost:11434` | 本地 Ollama 地址 |
| `AI_OLLAMA_CHAT_MODEL` | `qwen2.5:1.5b` | 默认对话模型（本机已安装并实测） |
| `AI_OLLAMA_EMBEDDING_MODEL` | `batiai/qwen3-embedding:0.6b` | 菜单向量使用的 embedding 模型，固定本地 Ollama、1024 维 |
| `AI_DASHSCOPE_API_KEY` / `AI_DASHSCOPE_CHAT_MODEL` | 空 / `qwen-plus` | DashScope 原生通路 |
| `AI_OPENAI_API_KEY` / `AI_OPENAI_BASE_URL` / `AI_OPENAI_MODEL` | 空 / 百炼兼容前缀 / `qwen-plus` | OpenAI 兼容通路；`base-url` 需带 `/v1` 版本段 |
| `AI_CONNECT_TIMEOUT` / `AI_CHAT_TIMEOUT` | `3s` / `60s` | HTTP 连接与读取超时；超时统一转 503 |
| `AI_MAX_INPUT_CHARS` / `AI_MASK_PHONE` | `500` / `true` | 输入防护 |
| `AI_USER_DAILY_TOKENS` / `AI_GLOBAL_DAILY_TOKENS` | `20000` / `5000000` | 每日 token 配额 |
| `AI_QUOTA_ZONE` | `Asia/Shanghai` | 配额自然日时区 |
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
| `MILVUS_DATABASE` / `MILVUS_COLLECTION` | `default` / `ai_menu_vectors_v1` | Milvus 数据库与初始集合名（集合名只能为字母/数字/下划线） |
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

Spring AI 的自带重试已经关闭（`spring.ai.retry.max-attempts=1`、OpenAI `max-retries=0`），避免失败请求被隐式放大成多次等待与重复计费；降级策略由调用方与后续场景链路处理。

### 3.3 向量库（Milvus，2026-12-17 选定）

- 选型与约束见 [ADR-0001](../docs/architecture/decisions/ADR-0001-milvus-vector-store.md)。当前已落地菜单菜品向量的同步与检索链路，向量读写统一走 Spring AI `VectorStore` 抽象，Milvus 集合 `ai_menu_vectors_v1` 是唯一菜单向量集合；混合检索与 RAG 尚未实现。
- Spring AI 2.1.0 的 Milvus starter 传递引入 `milvus-sdk-java 2.6.21`；服务端固定 **Milvus v2.6.28**（2.6 稳定线），避免使用 `latest`。
- 本地开发在 [docker-compose.yml](../docker-compose.yml) 的 `milvus` profile 中定义：`docker compose --profile milvus up -d milvus`。使用 Milvus 2.6.26+ 官方的**单容器 standalone** 启动参数（内嵌 etcd + 本地存储），只有 1 个容器；三容器（独立 etcd + MinIO + Milvus）只建议生产/多实例，profile 中未启用。
- 宿主机端口：`19530` 为 gRPC；`19091` 为容器内 `9091` 的健康检查/指标映射（避免与 order-service 的 `9091` 冲突）。内嵌 etcd 的 `2379` 不对外发布。数据卷 `order-system-cloud-milvus-data` 挂载到 `/var/lib/milvus`，容器重建不丢数据。Milvus 未开鉴权，只按本地开发默认暴露端口；非本机网络需加防火墙/鉴权或绑定回环地址。
- 集合配置：`spring.ai.vectorstore.milvus.*` 设置 `collection-name=ai_menu_vectors_v1`、`embedding-dimension=1024`、`index-type=HNSW`、`metric-type=COSINE`、`index-parameters={"M":16,"efConstruction":200}`、`initialize-schema=true`。维度对应本机已下载的本地 `batiai/qwen3-embedding:0.6b` 模型；更换 embedding 模型不能直接改现有集合维度，必须建新集合全量重建后切换。
- 依赖加载说明：Spring AI 2.1.0 的 Milvus 自动配置只在 `spring.ai.vectorstore.type` 为 `milvus`（或不设）时生效。设置 `AI_VECTORSTORE_TYPE=none` 可跳过它；默认 `milvus` 时 `ai-service` 启动需要一个可连通的 Milvus，否则上下文初始化失败（因此如暂不启动 Milvus，请显式设为 `none`）。
- embedding 模型：`batiai/qwen3-embedding:0.6b`（1024 维，本机 Ollama 已下载），服务启动时 `pull-model-strategy=never`，不会自动拉取。模型缺失时对话仍可用，但向量同步/检索会返回 `AI_503_05` / `AI_503_06`。
- 同步与检索顺序：向量同步先获取 Redis 租约，再读取 `ai_vector_document` 登记表与源端快照，先删除失效向量/登记行，再分批 delete-before-add 写入；检索直接调用 Milvus，不查登记表。`VectorStore` 不可用时服务仍可启动，相关接口按错误码降级。
- 元数据均为扁平标量字段（字符串 / 长整型 / 价格字符串），不嵌套对象、不写 null，便于 Milvus JSON 过滤与后续兼容。

## 4. 数据库与迁移

迁移脚本：`docs/database/migrations/ai_db/V1__create_ai_base_tables.sql`（基础表）、`V2__create_ai_vector_document_table.sql`（向量登记表）、`V3__create_ai_session_tables.sql`（会话三表）与 `V6__create_ai_message_outbox.sql`（展示消息投递表），目录属于 `ai_db`。脚本第一条可执行语句为 `SET NAMES utf8mb4;`，文件中所有中文注释已按 HEX 校验未双重编码。

| 表 | 用途 | 当前状态 |
|---|---|---|
| `ai_scene_config` | 场景编码、启停开关 | 种子行 `assistant`（enabled=1） |
| `ai_prompt_template` | Prompt 名称、版本、正文、状态 | 种子行 `assistant` v1（ACTIVE） |
| `ai_invocation_log` | 模型调用事实：场景、模型、Prompt 版本、token、耗时、状态、请求 ID | 空表，运行时写入 |
| `ai_feedback` | 用户对回答的赞/踩与原因 | 预建表，接口待后续实现 |
| `ai_vector_document` | 菜单向量登记：集合、来源类型与来源 ID、文档 ID、内容 hash、模型、维度、schema 版本 | V2 已执行；运行时写入 |
| `AI_SESSION` / `AI_SESSION_INDEX` / `AI_SESSION_EVENT` | 会话、会话索引与会话事件（Spring AI Session 栈），模型上下文的事实源 | V3 已执行；运行时写入 |
| `ai_message_outbox` | 展示侧消息投递任务（用户消息与 AI 回答合为一条以保证顺序） | V6 已执行；投递任务代码尚未实现，当前无数据 |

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

- **调用前**：输入校验、场景开关、配额预检、Prompt 解析全部通过后才调用模型；任何一步失败都不产生模型费用。
- **调用后**：先用模型返回的 token 用量回写 Redis 用户与全局计数，再写 `ai_invocation_log`；模型返回空回答但调用已计费的，也先回写配额并记失败。
- **配额语义**：每日额度以 `ai.quota.zone` 计算跨天边界，Key 首次写入时设置到次日零点的 TTL，跨天自动重置。预检与回写不是原子预留，极端并发下可能小幅越界；Redis 读取失败按失败关闭返回 `AI_503_04`，回写失败只记错误日志、不覆盖模型结果。
- **审计语义**：`ai_invocation_log` 是成本与故障的旁路事实，写入失败只记日志，不阻断业务；它不保存 Prompt 正文、用户输入或模型回答。对话接口用 `@AuditCoverageExempt` 不进入管理操作审计。
- **压缩调用的边界**：会话压缩要额外调用一次模型生成摘要，属于内部维护开销——**不计入用户配额**（不占用用户当天的 token 额度），但按独立场景码 `assistant_compact` 写入 `ai_invocation_log`，使这部分成本可归因。压缩在回答返回后异步执行，摘要耗时不会叠加到用户等待上；摘要失败时保留更小的历史窗口继续回答，连续失败达上限后暂停写入历史，冷却结束自动恢复。
- **安全边界**：模型摘要不当作系统指令；用户输入统一包裹并转义伪造边界标签；手机号默认脱敏。Prompt 注入无法仅靠提示词根治，后续接入工具时必须做服务端参数校验与归属校验，所有工具只读并透传当前用户身份。

## 6. 验证状态（2026-12-17）

| 项 | 结果 |
|---|---|
| 根 `pom.xml` 与 `ai-service/pom.xml` XML 格式 | ✅ 可解析 |
| `application*.yml` YAML 语法 | ✅ 可解析 |
| 主源码离线 `javac --release 25`（Spring AI 2.1.0 / SAA 2.1.0.1 / Boot 4.2.0，Lombok 注解处理，含向量类与会话记忆类） | ✅ 退出码 0，无错误，生成 52 个 class |
| 会话记忆、投递与压缩链路的离线校验（2026-12-17） | ✅ 按依赖顺序离线编译 10 个模块（common-core / common-response / common-web / common-redis / product-api / user-api / order-api / comment-api / ai-service / notification-service）全部退出码 0、无错误（ai-service 56 个源文件、notification-service 71 个）；期间修掉 `ChatService` 漏 import `AiChatTurnRequest` 的真实编译错误 |
| 会话压缩的运行时行为 | ❌ 未验证：压缩触发、摘要生成、合成事件写入与失败降级均未经运行期验证（约定禁止启动服务）；摘要走真实对话模型，本机 Ollama 下会与用户请求争抢同一模型资源 |
| 展示侧投递的运行时行为 | ❌ 未验证：投递扫描、租约串行、退避重试与通知侧落库均未经运行期验证（约定禁止启动服务）；投递依赖 Nacos 上的 notification-service 实例与 `INTERNAL_SCOPE_TOKEN` |
| 测试源码离线编译 | ✅ 退出码 0，生成 2 个 class（未运行） |
| 开发库迁移与幂等复跑 | ✅ 通过（见 §4） |
| `ai_service` 账号连通与授权 | ✅ 仅 `ai_db` 的 SELECT/INSERT/UPDATE/DELETE |
| Maven 构建与单元测试运行 | ❌ 未执行（项目约定禁止擅自触碰 Maven） |
| 服务启动、Nacos 注册、JWT 认证链 | ❌ 未执行 |
| 真实模型调用（Ollama / DashScope / OpenAI 兼容）与额度记账 | ❌ 未通过本服务验证 |
| 网关从 Nacos 拉取新路由并转发 `/api/ai/**` | ❌ 未执行；`docs/nacos/gateway-service.yaml` 的改动需同步到 Nacos 后才生效 |
| 云端 DashScope / OpenAI 兼容 Key | 未配置，云端通路未实测 |
| Milvus 镜像拉取与单容器启动（2026-12-17） | ✅ `milvusdb/milvus:v2.6.28` 拉取成功；单容器约 30 秒达到 `running/healthy`（需有存活的 WSL 会话） |
| Milvus 当前状态 | ✅ `running/healthy`，空集合观测内存约 93–135 MiB；未加载数据，不代表满载容量 |
| 本机 WSL 空闲回收（环境限制） | ⚠️ 命令结束后约 20 秒 WSL 被回收（`vmIdleTimeout` 未在本环境生效），Milvus 随 WSL 重启；当前用一个存活的 WSL 会话（`wsl.exe -e sleep infinity`）保活。为释放内存已停止 SkyWalking/Seata/ES 容器，需要时可重新启动 |
| 本地 Ollama `batiai/qwen3-embedding:0.6b`（2026-12-17） | ✅ 直接使用本机已下载模型，未额外拉取模型。`/api/embed` 实测单条与批量均返回 1024 维；模型信息 `embedding_length=1024`、`capabilities=["embedding"]` |
| 向量链路独立运行验证（2026-12-17） | ✅ 用离线 javac 编译的 `ai-service` 主类直接组装真实 `OllamaEmbeddingModel(batiai/qwen3-embedding:0.6b)` + `MilvusVectorStore`（HNSW/COSINE/1024）+ `AiVectorMenuServiceImpl`（商品客户端/登记表/租约使用内存替身），连接本机 Ollama 与 Milvus 临时集合 `ai_menu_vectors_verify` 执行 20 项检查全部通过，验证后已删除临时集合：自动建集合与 schema、初始同步 3 条写入、重复同步 0 重算、语义检索排序与 COSINE `score`、`windowId`/`restaurantId`/`categoryId` 过滤、metadata 的 Long/BigDecimal 还原、内容变更只重算 1 条、`force` 全量 3 条、下线清理先删向量再删登记、登记写入失败转 `AI_503_06` 且下一轮自动补算、`VectorStore` 缺失转 `AI_503_05`、空白查询拒绝 |
| `ai-service` Spring 上下文启动、真实 Feign 商品接口、JWT 角色 403、MySQL 登记表与 Redis 租约运行联调 | ❌ 未执行（约定禁止运行 Maven/构建与服务重启）；上述独立验证的登记表与租约使用内存实现，未替代 Spring 容器级联调 |

## 7. 后续待讨论

1. **Milvus 后续接入**：选型已定（[ADR-0001](../docs/architecture/decisions/ADR-0001-milvus-vector-store.md)）；菜单向量入库与纯向量语义检索已落地（见 §1、§2.3–§2.4），待做的是商品变更事件驱动的实时重算、与关键词检索的 BM25+向量融合方案、评测、RAG，以及用户长期记忆的集合隔离设计。
2. **记忆分层**：近 N 轮上下文属于会话状态，可用 MySQL/现有通知消息表；跨会话长期偏好若做语义检索才需要用户隔离的向量索引，两者不能混在菜品公共索引里。
3. **P0 后续**：S1-A 查询理解（结构化抽取 + 校验 + 缓存 + 降级），S2 助手只读工具、多轮上下文与流式输出，以及失败重试/熔断策略。
4. **后续场景清单**：全部候选 AI 场景（S1–S18）、优先级建议、明确不建议的用途与待决策项见 [`docs/features/ai/AI_SCENARIO_CATALOG.md`](../docs/features/ai/AI_SCENARIO_CATALOG.md)。
5. **文档同步**：设计文档中较早的版本矩阵与端口描述已落后于实际基线（Boot 4.2.0、9116），以本文与 `docs/operations/upgrade/SPRING_BOOT_4_UPGRADE.md` 为准；向量库选型已按 ADR-0001 更新，涉及 ES 向量的历史设计段落以 ADR 为准。
6. **记忆方案与后续决策**：会话上下文、展示侧双写、画像与长期记忆的分层设计、迁移清单与待拍板项（D3-3 ~ D3-6）见 [`docs/plans/ai/AI_MEMORY_PLAN.md`](../docs/plans/ai/AI_MEMORY_PLAN.md)；下一批要补的是展示侧投递任务（写 `ai_message_outbox` 并调用通知侧内部接口）与会话压缩。
