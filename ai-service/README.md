# ai-service

校园食堂点餐系统的独立 AI 基础能力服务：统一装配 Spring AI 2.1.0 的聊天模型通路，提供场景开关、版本化 Prompt、输入防护、token 配额、会话记忆、模型降级链与模型调用审计；并通过本地 Ollama embedding + Milvus 提供菜单菜品的向量入库与语义检索。当前已落地 **助手多轮对话（只读工具 / 会话压缩 / SSE 流式 / 反馈）、帮助中心与古诗知识库 RAG、搜索查询理解（`search_intent`，含多轮追问改写）、事件驱动菜单向量同步、L2 用户画像摘要（P2-5）、L3 跨会话长期偏好记忆（P2-6，默认关闭 + 白名单灰度）与工单辅助内部接口（P2-4）**；混合检索的 RRF 融合与实时回查在 `search-service` 侧实现，本服务只提供向量候选与意图理解。完整能力现状与未完成项见 [`docs/features/ai/AI_GAP_STATUS_2026-12-23.md`](../docs/features/ai/AI_GAP_STATUS_2026-12-23.md)（含 2026-12-25 运行期复核更新）。

> AI 是增强层，不是业务判据层：当前不调用任何业务写接口，也不把模型输出当作金额、库存、订单状态、优惠资格或退款额度的事实来源。业务浏览、下单、支付不依赖本服务可用性。

## 1. 已落地范围

| 能力 | 状态 | 说明 |
|---|---|---|
| 独立 Maven 模块与启动入口 | ✅ | 端口 `9116`，注册 Nacos 服务名 `ai-service` |
| 无状态 JWT 资源服务器 | ✅ | 复用 `auth-service` 的 RSA 公钥、Redis 注销黑名单与 `JwtUserIdentity` 内部身份解析 |
| 三模型通路装配 | ✅ | Ollama / SAA DashScope / OpenAI 兼容协议，由 `AI_CHAT_PROVIDER` 单选项切换；默认首选为 `openai` 通路（指向百炼兼容端点），模型 `qwen4-35b-a3b` |
| `POST /api/ai/chat` 对话（仅 `CUSTOMER`） | ✅ | 输入防护 → 场景开关 → 配额原子预留 → Prompt 版本 → 并发槽位 → 模型网关（熔断/重试/备用链）→ 按实际用量结算 → 调用审计与指标；非 `CUSTOMER` 角色返回 403 |
| 会话上下文（L1 会话记忆） | ✅ | 会话表 `AI_SESSION` / `AI_SESSION_INDEX` / `AI_SESSION_EVENT` 已建；Spring AI Session 栈由本服务显式装配；请求带 `conversationId` 即按轮数与 token 预算装载历史。会话不可用时降级为无上下文，不影响回答 |
| 会话压缩与摘要 | ✅ | 轮数超 `context-turns` 或 token 超 `context-max-tokens` 即触发：窗口内保留最近 `summary-keep-turns` 轮原文，更早的对话由模型折成会话内合成摘要。压缩在回答返回后异步执行，不计入用户配额，按 `assistant_compact` 场景码单独记审计 |
| 展示侧消息通道 | ✅ | 回答生成后写入 `ai_db.ai_message_outbox`（一条任务含用户消息与 AI 回答），投递器定时扫描并送到通知侧 `/internal/chat/ai-turn` 落库；前端用 HTTP 响应渲染，消息页是异步补齐后的收敛结果 |
| 流式对话（SSE） | ✅ | `POST /ai/chat/stream`（`text/event-stream`，`SseEmitter`）增量输出，协议区分 `reasoning` / `content` 分片；学生端分片接收与 Nginx 转发配置已接。真实部署、模型流式与断连计费尚未运行验证 |
| 知识库 RAG | ✅ | 知识文档上传登记、解析切块、异步索引、检索闭环；独立集合 `ai_knowledge_vectors_v1`；`help_center` 场景（无依据拒答）与 `poetry` 古诗场景已接；Vue 管理端已有知识库页面（含只读详情抽屉与检索测试入口，见 §2.13）。语料治理与引用追溯运行验证待补 |
| 搜索查询理解 | ✅ | `POST /ai/search/understand`（仅 `CUSTOMER`）：`search_intent` 场景，Prompt v3（V17，正面少样本）输出结构化 `SearchIntent`，服务端按词表归一化并按原句确定性校正价格方向与窗口/分类编号；意图缓存（24h，多轮缓存键含上下文摘要）与降级由 `search-service` 负责。支持可选 `context`（≤3 轮 `{query, intent}`）多轮追问改写：模型合并 + `SearchContextSlotMerger` 确定性槽位继承/覆盖，并返回 `rewrittenQuery` 供向量召回 |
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
| 工单内部辅助（P2-4） | ✅ | `POST /internal/ai/tickets/{index,similar,delete,draft}`，独立集合 `ai_ticket_vectors_v1` + 台账 `source_type=support_ticket`，`TicketTextSanitizer` 二次脱敏；草稿仅生成 `DRAFT` 绝不自动发送。2026-12-25 经网关实测索引、相似召回、学生 403 与草稿回读（见 §2.9） |
| L2 用户画像摘要（P2-5） | ✅ | 表 `ai_user_profile`（V20 已执行）；仅 `assistant` 场景把画像注入 Prompt；订单派生后做脱敏与字符上限裁剪。2026-12-25 修复「状态值需用中文标签」与「`/orders/list` 无明细时回查 `/orders/{orderId}`」两处集成缺陷后经网关实测生效（见 §2.10） |
| L3 长期偏好语义记忆（P2-6） | ✅ | 默认关闭 + 白名单灰度（`ai.memory.long-term.enabled=false`）；仅接受用户显式表达或确认（禁止模型推断）；独立集合 `ai_user_memory_v1` + 台账 `ai_user_memory`（V21 已执行）；召回强制 `userId` 过滤、topK≤3、阈值≥0.35；偏好统一永久保存（2026-12-25 三次拍板，V22 已执行移除 `expires_at`），仅用户主动删除/清空或账号注销清理；用户可查看/删除单条/清空全部；账号注销经内部接口联动清理。2026-12-25 端到端 54/54 通过（见 §2.11） |
| 长期记忆用户控制入口 | ✅ | `GET/DELETE /api/ai/memory`、`POST /api/ai/memory`、`POST /api/ai/memory/confirm`、`DELETE /api/ai/memory/{id}`，仅 `CUSTOMER`，用户编号只从 JWT 解析；查看/删除不依赖功能开关与白名单 |
| 对话内长期记忆提议（G6，2026-12-30） | ✅ | 对话响应新增可选字段 `memoryProposal`（`AiChatResponse` 第 13 个分量，无提议为 `null`），流式 `done` 与非流式共用同一契约；判定走 `AiMemoryProposalServiceImpl`（偏好表达闸门 → `SET NX` 会话占位 → 严格 JSON 结构化判定 → 服务端敏感与易变事实复核），失败一律按无提议降级；判定调用独立场景码 `memory_proposal` 计入审计与指标且不额外扣用户配额；模型永不自动写入记忆，确认仍走 `POST /api/ai/memory/confirm` |

### 1.1 当前明确未实现

> 完整的缺口台账（按 P0 → P1 → P2 编号，共 22 项，含现状代码位置、影响、建议方案、验收标准与推进顺序）见 [`docs/features/ai/AI_CAPABILITY_GAPS.md`](../docs/features/ai/AI_CAPABILITY_GAPS.md)。以下只列与本服务代码直接相关的部分。

- **多轮追问改写已落地并完成运行期验证（2026-12-25）**：`POST /ai/search/understand` 支持可选 `context`（最多 3 轮 `SearchContextTurn`，放 `product-api` 共享），历史查询先经 `inputGuard.prepare` 脱敏清洗，模型合并后再经 `SearchContextSlotMerger` 确定性合并（价格未提则继承、提及则覆盖；口味按维度组替换；窗口/分类编号原句校验；关键词去修饰词与明确否定词），返回 `rewrittenQuery` 供向量召回。真实网关复测 M007 改口继承全部落在新窗口、M001 保留 15 元上限；评测集与基线见 D-EVAL 报告。用户隔离长期记忆（P2-6）已按拍板口径落地并默认关闭，见 §2.11。
- **混合检索的剩余边界**：RRF 融合与实时回查在 `search-service` 落地并已网关实测；2026-12-24 快照新增 `mandatoryTasteTags`（固定口味）后已重建 ES 索引并默认开启 `taste-filter-enabled=true`（包含用 `tasteTags`、排除只用 `mandatoryTasteTags`，可调口味菜品不再被误杀）；2026-12-25 已修复无索引覆盖口味维度时的软过滤降级、`sliceRecheck` 先过滤后切片、多轮窗口改口继承三处评测缺陷；剩余为评测集与权重调参（D-EVAL）。
- **向量同步时效指标待补**：事件驱动增量同步已落地（见上表），但「商品变更到可检索」的 SLA 指标未定义，事件丢失由每日对账补齐的演练未做。
- **会话清理与「清空历史」入口已落地并经网关演练（2026-12-25）**：`AiSessionCleanupTask` 每日 `03:30`（`ai.memory.cleanup-cron`）按租约清理过期 Spring AI 会话与超期 `ai_message_outbox`；`notification-service` 的 `AiChatRetentionTask` 每日 `03:15`（`notification.chat.ai-retention-cron`，默认保留 7 天、每批 200 条、最多 10 批）清理过期 AI 会话及其消息、已读与 outbox；用户侧新增 `DELETE /api/ai/chat/history`（仅 `CUSTOMER`）联动清空 Spring AI 会话、投递账本与通知侧 AI 会话，学生端助手页已有「清空」入口。2026-12-25 早期 P2-6 端到端脚本中清空历史会连同长期记忆一起归零；**2026-12-25 后续拍板解耦**：`AiChatHistoryServiceImpl` 已移除 `userMemoryService` 依赖，清空历史只清对话（会话/投递账本/通知侧展示消息），保留 L3 长期偏好（新单测覆盖，已重打包重启并经网关实测验证：清历史后 L3 台账与 Milvus 向量保留，单独调 `/ai/memory` 清空后归零）；账号注销仍强制清理 L3。定时清理任务本身的按日触发仍未在运行期等过一次调度。
- **画像（L2）与跨会话长期记忆（L3）已落地（2026-12-25）**：画像见 §2.10，长期偏好记忆见 §2.11。长期记忆默认关闭且只对白名单用户开放，开关、白名单、集合名与阈值均在 `ai.memory.long-term.*` 配置；未开启时不写入、不召回，不影响对话。剩余边界：本地 `qwen2.5:1.5b` 偶发直接输出 `searchMenu` 工具 JSON 而不是自然语言，属于模型能力问题，不影响记忆口径；长期记忆的「对话内提议 + 用户确认」已接入（2026-12-30，见 §2.12）：服务端在回答结束后下发待确认提议，由用户点「记住」后调用 `/ai/memory/confirm` 落库；模型侧仍不自动写入记忆。
- **展示侧消息是异步补齐的**：AI 回答先走 HTTP 响应渲染，消息页里的记录由投递任务异步落库，存在秒级窗口；投递失败按退避重试，超过上限后停止自动重投（告警规则尚未配置）。2026-12-21 冒烟发现 `notification-service` 只为 `CUSTOMER` 创建 AI 会话，非学生调用 `/ai/chat` 的展示消息投递会 403 重试；2026-12-24 已将 `/ai/chat` 与 `/ai/chat/stream` 收紧为仅 `CUSTOMER`（`@PreAuthorize("hasRole('CUSTOMER')")`），非学生角色直接 403，不再产生必然失败的投递，管理侧 AI 能力后续另设通道。
- **业务工具只读且参数语义受模型能力限制**：五个只读工具已落地（见上表），无写业务数据能力；本地 `qwen2.5:1.5b` 会把参数描述文字填入字符串入参（如 `getOpenWindows` 的 `keyword`），导致过滤无结果，工具本身仍 `SUCCESS` 且如实作答；越权构造（他人订单号/餐厅）只做代码层校验与单测，未做真实链路演练。换用支持原生 function calling 的模型可改善。
- **流式输出运行验证待补**：`POST /ai/chat/stream` SSE、模型增量输出、学生端分片接收与 Nginx 转发配置已落地；真实部署、模型流式输出、思考增量 token 计费与客户端断连中止上游调用尚未演练。
- **备用模型预算已拍板（2026-12-25）**：`ai.fallback.enabled` 在 `application.yml` 中默认已是 `true`，2026-12-23 已用百炼 `glm-5.4` 验证真实备用跳与真实 Redis/审计联动；`.env.example` 已补齐 `AI_FALLBACK_*` 变量与注释；api-key 为空时链长仍为 1。`D-FALLBACK-KEY` 拍板云端日预算上限 **¥20/天**（运维口径：DashScope 控制台日限额 + 环境变量是否注入 Key 控制，代码侧暂无按金额硬限流，如需代码级预算计数需另加 Redis 按提供方日预算累加并在 `AiChatGateway` 前置拦截）。
- **Prompt / 场景管理**：服务端管理接口、模板变量白名单校验、Prompt 30s 短 TTL 缓存已完成；2026-12-24 V18 将场景级超时/并发/每日配额/思考开关下沉到 `ai_scene_config` 并接入配额、限流与网关超时，Vue 管理端已新增「AI 场景与 Prompt」页（`AiConfigView.vue`）。**2026-12-25 思考开关模型层已落地**（D-PROMPT-GRAY 拍板「接 DashScope 推理模型」）：`ai.thinking.*` 配置 + 网关按场景 `thinking_enabled` 动态选择思考跳（`enable_thinking=true`，思考 token 计入现有用量/配额/审计，失败回落主/备模型），默认关闭、密钥只从环境变量注入，须与云端日预算 ¥20/天配合。**剩余**：Prompt 灰度发布未做（D-PROMPT-GRAY）；思考模型的真实 DashScope 思考调用需配置 Key 后运行验证（本轮仅单测与配置校验）；管理端写接口的运行期验证与并发压测待做。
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
- 当前装配五个只读业务工具（见 §1），只能查询不能写业务数据；模型输出不作为金额、库存、订单状态等业务事实来源。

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
- **只清对话历史、不清 L3 长期偏好**（2026-12-25 拍板解耦）：本接口不再调用 `userMemoryService.clearAll`，用户已确认保存的忌口/偏好长期保留，仅经 `/ai/memory` 入口单独删除；账号注销仍走 `/internal/ai/users/{userId}/account-deletion/cleanup` 强制清理 L3。该解耦改动已于 2026-12-25 重打包重启 `ai-service` 生效，并经网关 `verify_p26_memory.py` 56/56 实测验证（此前 54/54 为解耦前历史结果）。
- 返回 `data` 为删除的 Spring AI 模型上下文会话数量（无会话时为 `0`）。内部令牌缺失时直接拒绝（`COMMON_503`）。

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
- 单轮请求不传 `context` 时行为与旧版完全一致；多轮请求可传 `context`（最多 3 轮 `{query, intent}`），服务端合并槽位并在响应中返回 `rewrittenQuery` 供向量路召回；模型失败时由 `search-service` 降级继承上一轮已确认槽位。

### 2.7 错误码

| 错误码 | HTTP | 含义 | 调用方建议 |
|---|---|---|---|
| `AI_400_01` | 400 | 输入为空或必填参数缺失 | 补全输入，不重试 |
| `AI_400_02` | 400 | 输入超过长度上限（按 Unicode 码点计） | 删减内容，不重试 |
| `AI_400_03` | 400 | 仅支持对已成功的 AI 回答提交反馈 | 不重试 |
| `AI_400_04` | 400 | 知识文档参数不合法 | 修正参数，不重试 |
| `AI_400_05` | 400 | 长期记忆内容不合法（含手机号/证件号/地址/订单号/金额、指令性句式、超长或来源/类型不在白名单） | 换一种表述，不重试 |
| `AI_404_01` | 404 | AI 配置不存在或已被删除 | 刷新配置列表 |
| `AI_404_02` | 404 | 对应的 AI 调用记录不存在 | 检查 invocationId |
| `AI_404_03` | 404 | 知识文档不存在或已删除 | 刷新文档列表 |
| `AI_404_04` | 404 | 长期记忆不存在、已删除或不属于当前用户 | 刷新列表 |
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
| `AI_503_10` | 503 | AI 回复草稿生成结果不可用（空草稿或 JSON 无法解析） | 提示处理人稍后重试或手动回复，不写入伪草稿 |
| `AI_503_11` | 503 | AI 长期记忆功能未开启或当前用户不在灰度白名单 | 不提示用户重试，按功能未开放处理 |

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
- `thinkingEnabled` 2026-12-25 已接入模型层：仅当 `ai.thinking.enabled=true` 且端点/密钥/模型名齐备、同时该场景 `thinking_enabled=1` 时，网关把 DashScope 推理跳放在降级链首位（请求体带 `enable_thinking=true`），思考 token 计入现有用量/配额/审计，失败回落主/备模型；未开启思考的场景完全不触碰思考端点，不产生思考延迟与成本。默认 `ai.thinking.enabled=false`，本地单模型部署不受影响；真实 DashScope 思考调用需配置 `AI_THINKING_API_KEY` / `AI_THINKING_MODEL` 后运行验证（目前仅单测与配置校验）。
- `POST /prompts` 新建固定为 `DRAFT`，版本号取同场景最大值 + 1；`POST /prompts/{id}/activate` 在事务内锁定场景配置行后归档旧 `ACTIVE` 再激活目标版本，提交后失效本机 Prompt 短缓存。新建与启用均校验模板变量白名单。
- Vue 管理端页面：`AI 场景与 Prompt`（`AiConfigView.vue`，系统管理员侧栏「内容治理」分组），可编辑场景参数、查看/新建/启用 Prompt 版本。

### 2.9 工单内部辅助接口（P2-4，仅服务间调用）

```http
POST /internal/ai/tickets/index
POST /internal/ai/tickets/similar
POST /internal/ai/tickets/delete
POST /internal/ai/tickets/draft
```

- 控制器为 `AiTicketInternalController`，所有方法先经 `InternalScopeTokenVerifier` 校验请求头 `X-Internal-Token`；路径前缀 `/internal/**` 在 `AiSecurityConfig` 中放行 Spring Security（由 Token 校验兜底），且**不在网关路由白名单内**，学生或外部客户端不可直达。
- **集合与台账隔离**：向量写入独立 Milvus 集合 `ai_ticket_vectors_v1`（`AiTicketVectorStoreConfig` 提供 `TicketStore`，HNSW/COSINE，启动校验集合名不得与菜单或知识库集合重名）；复用 `ai_vector_document` 台账，`source_type='support_ticket'`、`doc_id`=工单公开 UUID、`source_id`=工单内部数字主键，内容哈希 + 模型 + 维度 + `schemaVersion=ticket_v1` 未变时跳过重复 embedding。
- **索引边界**：入向量库前经 `TicketTextSanitizer` 二次脱敏（身份证、手机号、邮箱、≥8 位连续数字、伪造标签与控制字符）并限长；metadata 只含来源类型、工单号、工单类型、餐厅/档口 ID（可空）、哈希、模型与 schema 版本，不写学生 user_id、订单号、内部备注或图片键。删除接口支持按工单 ID 批量清理向量与台账。
- **相似召回**：`POST /similar` 只按 `sourceType == 'support_ticket' && type == 工单类型` 过滤，不做权限模拟；调用方（`support-service`）负责回查业务库并逐条 `requireAccessible` 复核餐厅与类型权限。
- **草稿生成**：`POST /draft` 使用场景 `ticket_assist`（`AiScene.TICKET_ASSIST`，`KnowledgeMode.NONE`），Prompt 模板先经 `AiPromptTemplateValidator` 白名单校验再用 `AiPromptTemplateRenderer` 渲染 `{{ticket_type_label}}` / `{{category_options}}` / `{{similar_tickets}}`。完整复用配额预留/结算/释放、并发槽位、`AiChatGateway` 熔断降级、`ai_invocation_log` 审计与 `AiMetrics`。模型输出的 `categoryCode` 若不在调用方传入的白名单内会被置空丢弃（草稿保留）；`draftReply` 去标签并按 1000 UTF-16 码元截断；空响应抛 `MODEL_UNAVAILABLE`，解析失败抛 `AI_503_10`（已结算不退配额）。
- **场景边界**：`AiPromptTemplateValidator` 白名单变量为 `scene`、`user_input`、`profile`（预留给 P2-5）、`ticket_type_label`、`category_options`、`similar_tickets`；学生对话入口 `/ai/chat`（`AiChatServiceImpl.resolveScene`）仅允许 `assistant`、`help_center`、`poetry`，禁止通过 `scene` 参数调用 `search_intent` 或 `ticket_assist`。
- **上游管理端入口（support-service）**：`/support/management/tickets/{ticketId}/similar`（GET）、`/ai-draft`（GET/POST）、`/{ticketId}/category`（POST）与 `/ai-index/backfill`（POST，仅 `SYSTEM_ADMIN`/`GENERAL_MANAGER`）。草稿绝不自动发送，发送仍走既有 `POST /{ticketId}/reply` 并在成功后同事务把草稿标记为 `SENT`。

### 2.10 L2 用户画像摘要（P2-5）

- **存储与读取**：`AiUserProfileService` 按 `user_id` 读写 `ai_db.ai_user_profile`；`expires_at`（默认 7 天）未过期的快照直接返回，过期不返回并重算；`AiUserProfileCleanupTask` 每日按 `ai.profile.cleanup-cron` 用 Redis 租约批量物理删除过期行。
- **派生事实源**：透传当前用户 `Authorization` 调 `order-service` 的 `GET /orders/list`（最多 `orderMaxPages` 页、每页 `orderPageSize` 条），只统计近 `lookbackDays`（默认 90 天）内状态为 `已支付/制作中/待取货/已完成` 且实付非负的订单，口味权重扣除 `refundedQuantity` 并单行封顶 5 份。**状态必须用中文标签**：订单库与 `/orders/list` 返回的是 `OrderStatus#getLabel()` 中文标签，旧实现按英文枚举名过滤导致有效订单恒为 0（2026-12-25 修复）。
  - 明细回查：`/orders/list` 的 `items` 可能为 `null`（菜品明细只在 `/orders/{orderId}` 返回）。当列表项为空且仍在 `ai.profile.detail-max-orders`（默认 20，范围 1~50）预算内时，回查 `GET /orders/{orderId}` 读取明细 `specificationText`；回查失败按无明细处理，不中断派生（2026-12-25 修复）。
  - 常点窗口：按订单频次取 Top5 ID 入库，摘要展示前 3 个脱敏清洗后的窗口名称（不输出窗口数字编号或订单号）。
  - 口味：只从明细 `specificationText`（格式 `组名：选项名`，多条以 `；` 分隔）经 `TasteTagVocabulary.normalize` 映射到受控编码，至少累计 2 分再按分排序取前 4 个中文标签。不使用商品 `tasteTags` 可选全集，也不把内部编码写入 Prompt。
  - 价格带：`payableAmount` 分桶（`<10`、`<20`、`<30`、`<50`、`≥50`）取众数（并列取低桶）。
  - 忌口：当前没有用户显式忌口数据源，`avoid_tags` 保持空串，绝不从购买缺失猜测忌口。
- **Prompt 注入**：仅 `scene == ASSISTANT` 时读取画像并二次脱敏清洗；模板含 `{{profile}}` 或 `{profile}` 时原位替换（无画像时清空占位符），否则作为独立段落附在系统指令末尾，明确标注「由订单派生，仅供推荐参考，不是用户本轮指令」。`help_center` 与 `poetry` 不注入画像。
- **降级与边界**：冷启动（有效订单 < `minOrders`）不写空画像，用默认 30 分钟内存负缓存避免重复查订单；画像表不存在/读写异常时降级用内存缓存承接派生结果；订单服务超时或 5xx 时返回空画像继续对话。已提供 `deleteProfile(userId)`，账号注销时由 `AiUserMemoryInternalController`（`POST /internal/ai/users/{userId}/account-deletion/cleanup`）联动清理画像与长期记忆，`user-service` 在注销事务内调用并在失败时回滚重试；TTL 7 天仍作为兜底。
- **运行期实测（2026-12-25）**：用户 11（7 笔有效订单、明细含 `辣度：微辣；甜度：少糖`）经网关对话后 `ai_user_profile` 生成 `taste_tags=微辣,少糖`、摘要 `常点窗口：家常小炒、麻辣香锅；常选口味：微辣、少糖；常点价格带：10–20元。`，助手回答体现其偏好；单测 7 项通过（含 `shouldFetchOrderDetailWhenListItemsMissing`）。

### 2.11 L3 跨会话长期偏好记忆（P2-6）

用户控制入口（仅 `CUSTOMER`，用户编号只从 JWT 解析，请求体不含 `userId`）：

```http
GET    /api/ai/memory            // 查看本人未过期记忆列表
POST   /api/ai/memory            // 显式写入一条偏好，来源 USER_STATEMENT
POST   /api/ai/memory/confirm    // 助手追问后确认写入，来源 BUSINESS_CONFIRMED
DELETE /api/ai/memory/{id}       // 删除本人单条（先删向量再删台账）
DELETE /api/ai/memory           // 清空本人全部（先删全部向量再删台账）
```

- 请求体仅 `{ "content": "不吃香菜" }`；`@Size(max=240)` 为静态兜底，业务上限由 `ai.memory.long-term.max-content-chars`（默认 120 码点）在服务层做最终校验，超长返回 `AI_400_02`。
- **查看/删除不要求功能开启或白名单命中**（L3-C4：用户始终能看见并抹掉数据）；写入接口在功能关闭或用户不在白名单时返回 `AI_503_11`。
- **只接受显式来源**：`memory_type` 仅允许 `EXPLICIT_PREFERENCE`，`source` 仅允许 `USER_STATEMENT` / `BUSINESS_CONFIRMED` / `ADMIN`，服务层拒绝 `MODEL_INFERRED` 等任何模型推断来源。
- **内容准入**：写入前经 `TicketTextSanitizer` 脱敏清洗并做防投毒校验；命中手机号、证件号、地址、订单号、金额或指令性句式返回 `AI_400_05`。同一用户相同 `content_hash` 去重且**不延长过期时间**（L3-C6）。
- **存储与隔离**：台账 `ai_db.ai_user_memory`（V21）+ 独立 Milvus 集合 `ai_user_memory_v1`（`AiUserMemoryVectorStoreConfig`，启动校验集合名不得与菜单/知识库/工单集合重名）。写入顺序：先落台账 `PENDING`（预生成 `doc_id`）→ 写向量 → 改 `ACTIVE`；向量写失败保留 `PENDING` 并返回可重试错误。删除顺序：先删向量再删台账，向量删除失败返回 `AI_503_05` 不删台账，避免产生幽灵记忆。越权删除他人条目按不存在处理（`AI_404_04`）。
- **召回口径**：仅 `assistant` 场景；`enabled=true` 且当前用户命中 `allowed-user-ids` 时，以本轮用户输入检索独立集合，过滤条件由服务端强制注入 `userId`（不信任模型或请求参数），`topK` ≤ 3、相似度阈值 ≥ 0.35，命中后再按台账与 metadata 二次核对归属与状态。仅注入到 `assistant` 角色上下文，单条 ≤ 120 字，明确标注为历史偏好、当轮表达优先。召回或 embedding 异常静默跳过，不阻断对话。
- **留存与注销**：偏好统一永久保存，不设过期时间（V22 已移除 `expires_at` 与过期索引，无过期清理任务），仅用户主动删除/清空或账号注销时清理。账号注销由 `POST /internal/ai/users/{userId}/account-deletion/cleanup`（`AiUserMemoryInternalController`，校验 `X-Internal-Token`，不在网关路由内）联动删除该用户长期记忆向量、台账与 L2 画像；失败返回 503 并保留 `DELETING` 标记，由 `user-service` 事务回滚重试与 ai-service 定时重试任务共同收敛。
- **过期与清空历史边界（2026-12-25 更新）**：`DELETE /api/ai/chat/history` 已解耦，**不再联动删除 L3**；清空全部走 `DELETE /api/ai/memory`，单删走 `DELETE /api/ai/memory/{id}`。
- **运行期实测（2026-12-25，解耦前历史记录）**：`.local/verify_p26_memory.py` 端到端 54/54 通过，覆盖显式写入/确认、去重不续期、10 个投毒样本与超长拦截、白名单拒绝（`AI_503_11`）、双账号隔离（列表/向量过滤/对话回答均不含他人偏好）、单条删除与越权 404、清空历史联动（当时联动规则，现已改为保留 L3）、清空全部、注销内部清理（台账/向量/画像归零）、错误内部令牌 401。拍板口径与实现映射见 [`AI_LONG_TERM_MEMORY_DECISIONS.md`](../docs/features/ai/AI_LONG_TERM_MEMORY_DECISIONS.md) §5。

### 2.12 对话内长期记忆提议（G6，2026-12-30）

回答生成后，服务端判断用户本轮是否明确表达了一个值得长期记住、且尚未记录过的偏好，
判断结果以「待确认提议」随对话响应下发；**模型永远不能自动写入记忆**，写入仍由用户点「记住」后调用 `POST /api/ai/memory/confirm` 完成。

**落点**：不新增 SSE 事件类型。`AiChatResponse` 新增第 13 个分量 `AiMemoryProposalVO memoryProposal`，
无提议为 `null`，有提议为 `{ "content": "一句话偏好" }`；流式 `done` 事件的数据即 `AiChatResponse`，
非流式 `POST /api/chat` 返回同一结构，旧客户端忽略未知字段即可。

**判定链路**（`AiMemoryProposalServiceImpl`，任一步不通过即「无提议」）：

1. 功能开关与灰度白名单与写入路径同口径；功能未开启时不提议（否则用户点了「记住」必然失败）。
2. 仅 `assistant` 场景；帮助中心与古诗场景不涉及用餐偏好。
3. 偏好表达闸门：用户消息未命中偏好表达词正则时直接返回「无提议」，**不发起模型调用**；
   该闸门只控制成本、不参与最终结论，召回有取舍（用词之外的习惯表达会漏提）。
4. 会话占位：同一会话最多一条，Redis Key `ai:memory-proposal:{conversationId}`，`SET NX` + 7 天 TTL；
   Redis 不可用或状态无法确认时失败关闭（不提议）。
5. 结构化判定：复用 `AiChatGateway`（同一降级链、熔断与重试），系统指令内联在代码里
   （规则随代码发布，不进 Prompt 版本表），要求模型只输出 `{"proposal": "..."}`；
   服务端只提取该字段。总时长预算 15 秒，超时按无提议处理。
6. 服务端复核：长度 ≤ 60 码点、敏感信息、指令性句式、易变业务事实（库存/订单状态）、
   账号身份信息、与已有记忆重复（归一化比对）。

**成本口径**：判定调用按独立场景码 `memory_proposal` 写入调用审计与运行指标，token 计入审计，
但**不额外扣用户配额**——用户已为这一轮对话付过一次配额，提议是附加能力。

**内容判定口径**：敏感信息与指令性句式的判定收敛到唯一事实源 `AiMemoryContentPolicy`，
写入路径与提议路径共用，避免口径漂移。判定顺序固定为「先判定、后脱敏」：
`TicketTextSanitizer` 会把手机号替换成占位符，先脱敏再判定会让带手机号的内容看起来已经安全从而绕过拦截。
该类另有两类**仅用于提议闸门**的判定：`containsVolatileBusinessState`（库存、有货缺货、售罄、订单状态）
与 `containsIdentityInfo`（账号、密码、学号、工号、银行卡）。

**失败降级**：Redis、模型、JSON 解析任一环节异常都只记日志并返回空提议，绝不影响本轮回答返回。
判定调用放在主调用释放并发槽位之后单独占用槽位，不长时间占着模型容量。

**验证边界**：2026-12-30 离线验证——主源码 193 文件 `javac` 编译通过；本服务 42 个测试类 242 例离线跑测通过
（新增 `AiMemoryProposalServiceImplTest` 15 例）。未做真实模型端到端验证与运行期联调。

### 2.13 知识库管理端详情与检索测试（G7，2026-12-30）

管理端知识库页（`KnowledgeBaseView.vue`）新增只读详情抽屉与检索测试入口，均只对 `SYSTEM_ADMIN` / `GENERAL_MANAGER` 渲染；只读查询不写台账或向量，不影响学生端帮助中心检索。

| 方法与路径（经 Gateway `/api`） | 权限及行为 |
|---|---|
| `GET /ai/admin/knowledge/documents/{id}` | `SYSTEM_ADMIN` / `GENERAL_MANAGER`；返回 `AiKnowledgeDocumentVO` 单篇详情；文档不存在或已删除返回 404 `AI_404_03`；`@AuditCoverageExempt` 只读豁免 |
| `POST /ai/knowledge/search` | 任意已认证用户；请求体 `AiKnowledgeSearchRequest`（`query` 必填、最长 500；`topK` 1~100；`minSimilarity` 0~1；`category` 可选，最长 64）；返回 `AiKnowledgeSearchResponse{query, hits}`；向量库未启用或检索异常返回 503 `AI_503_05`；`@AuditCoverageExempt` 只读豁免 |

- 详情抽屉展示标题、原件来源、分类、格式与版本标签、启用状态、切块数、向量索引状态、最近索引时间、向量模型与索引结构，并提供原件下载入口（凭 `fileKey` 走文件服务）。
- 文档 `indexStatus` 不是 `READY` 时提示「向量索引未就绪」，不按错误处理；`FAILED` 时额外展示服务端 `lastError` 摘要。
- 检索测试只传查询词与可选分类，`topK` 与 `minSimilarity` 取服务端默认值；命中片段展示标题、分类、章节/块序号（`chunkIndex` 从 0 开始，页面显示为「第 N 块」）、片段正文、相似度与向量写入时间。
- 是否无结果以服务端返回的 `hits` 是否为空为准，前端不做二次过滤；空结果显示「没有命中片段」。
- 检索接口本身不限管理角色，供对话工具与帮助中心复用；管理端详情接口由类级 `@PreAuthorize("hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER')")` 保护，其他角色返回 403。

## 3. 配置

### 3.1 环境变量

| 变量 | 默认值 | 说明 |
|---|---|---|
| `AI_SERVER_PORT` | `9116` | 服务端口（`9115` 已被 `audit-service` 占用） |
| `AI_DB_URL` / `AI_DB_USERNAME` / `AI_DB_PASSWORD` | 本地 `ai_db` / `ai_service` / 开发密码 | 仅能访问 `ai_db` |
| `AI_CHAT_PROVIDER` | `openai` | `ollama` / `dashscope` / `openai`，同一时间只装配一个 ChatModel；默认 `openai` 指向百炼兼容端点 |
| `AI_OLLAMA_BASE_URL` | `http://localhost:11434` | 本地 Ollama 地址 |
| `AI_OLLAMA_CHAT_MODEL` | `qwen2.5:1.5b` | Ollama 通路对话模型（本机已安装并实测） |
| `AI_OLLAMA_EMBEDDING_MODEL` | `qwen3-embedding:0.6b` | 菜单向量使用的 embedding 模型，固定本地 Ollama、1024 维 |
| `AI_DASHSCOPE_API_KEY` / `AI_DASHSCOPE_CHAT_MODEL` | 空 / `glm-5.4` | DashScope 原生通路；密钥未配置时 SAA 会在启动装配阶段校验失败 |
| `AI_OPENAI_API_KEY` / `AI_OPENAI_BASE_URL` / `AI_OPENAI_MODEL` | 空（未设时回落 `AI_DASHSCOPE_API_KEY`）/ 百炼兼容前缀 / `qwen4-35b-a3b` | OpenAI 兼容通路（默认首选通路，指向百炼）；`base-url` 需带 `/v1` 版本段 |
| `AI_CONNECT_TIMEOUT` / `AI_CHAT_TIMEOUT` | `3s` / `60s` | HTTP 连接与读取超时；超时统一转 503 |
| `AI_MAX_INPUT_CHARS` / `AI_MASK_PHONE` | `500` / `true` | 输入防护 |
| `AI_USER_DAILY_TOKENS` / `AI_GLOBAL_DAILY_TOKENS` | `20000` / `5000000` | 每日 token 配额（用户总量 / 全平台） |
| `AI_SCENE_DAILY_TOKENS` | `15000` | 单用户单场景每日 token 上限，须不大于用户总量 |
| `AI_PROFILE_ENABLED` | `true` | L2 用户画像总开关（仅 `assistant` 场景注入） |
| `AI_PROFILE_MAX_SUMMARY_CHARS` / `AI_PROFILE_TTL_DAYS` | `120` / `7` | 画像摘要字符上限与快照有效期天数（过期即不入模并重算） |
| `AI_PROFILE_LOOKBACK_DAYS` / `AI_PROFILE_MIN_ORDERS` | `90` / `3` | 派生回溯天数与最少有效订单数（不足视为冷启动，不生成画像） |
| `AI_PROFILE_ORDER_PAGE_SIZE` / `AI_PROFILE_ORDER_MAX_PAGES` | `50` / `2` | 派生时拉取本人订单的分页大小与最大页数 |
| `AI_PROFILE_DETAIL_MAX_ORDERS` | `20` | 派生时 `/orders/list` 缺明细可回查 `/orders/{orderId}` 的最大订单数（1–50），控制对订单服务的额外调用次数 |
| `AI_PROFILE_CLEANUP_CRON` | `0 40 3 * * *` | 过期画像清理 cron（多实例走 Redis 租约单实例执行） |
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
| `AI_THINKING_ENABLED` | `false` | 场景级思考模型总开关；开启时须同时配 `AI_THINKING_API_KEY` 与 `AI_THINKING_MODEL` |
| `AI_THINKING_PROVIDER_NAME` | `dashscope-thinking` | 思考跳的提供方标识，必须与主/备提供方区分（熔断独立计数） |
| `AI_THINKING_BASE_URL` | `https://dashscope.aliyuncs.com/compatible-mode/v1` | 思考模型 OpenAI 兼容端点，需含版本段 |
| `AI_THINKING_API_KEY` / `AI_THINKING_MODEL` | 空 / 空 | 思考端点密钥（只从环境变量注入）与支持思考的推理模型名（如 `qwen-plus` / `qwen3` 系列） |
| `AI_THINKING_TIMEOUT_MS` | `60000` | 思考模型单次调用超时（毫秒，1000–180000），思考推理耗时通常高于普通对话 |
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
| `AI_MEMORY_LONG_TERM_ENABLED` | `false` | L3 长期偏好记忆总开关（默认关闭；开启后必须配置白名单，否则启动失败） |
| `AI_MEMORY_LONG_TERM_ALLOWED_USER_IDS` | 空 | 灰度白名单用户内部编号，逗号或空白分隔（如 `20,21`）；开启时必填 |
| `MILVUS_USER_MEMORY_COLLECTION` | `ai_user_memory_v1` | 长期记忆独立 Milvus 集合名，不得与菜单/知识库/工单集合重名 |
| `AI_MEMORY_LONG_TERM_TOP_K` / `AI_MEMORY_LONG_TERM_MIN_SIMILARITY` | `3` / `0.35` | 单轮召回上限（1–3）与 COSINE 相似度阈值（0.35–1） |
| `AI_MEMORY_LONG_TERM_MAX_CONTENT_CHARS` | `120` | 单条正文最大码点数（20–120）；偏好统一永久保存，无过期天数配置 |
| `AI_MEMORY_LONG_TERM_CLEANUP_CRON` / `AI_MEMORY_LONG_TERM_CLEANUP_BATCH_SIZE` | `0 50 3 * * *` / `200` | 过期记忆清理 cron 与单批行数（1–1000） |
| `AI_MEMORY_LONG_TERM_LOCK_LEASE_SECONDS` / `AI_MEMORY_LONG_TERM_DELETION_RETRY_INTERVAL_MS` | `30` / `60000` | 清理/删除重试任务的 Redis 租约秒数（5–600）与注销删除失败后的重试间隔毫秒（10000–3600000） |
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

- 默认首选模型（2026-12-28 起）：百炼 `qwen4-35b-a3b`（已实测 OpenAI 兼容端点返回 200），走 `AI_CHAT_PROVIDER=openai` + 默认 `base-url`（`https://dashscope.aliyuncs.com/compatible-mode/v1`）。启动前必须在环境变量中设置非空的 `AI_OPENAI_API_KEY` 或 `AI_DASHSCOPE_API_KEY`（两者设其一即可，前者优先）；模型 ID 可通过 `AI_OPENAI_MODEL` 覆盖。注意百炼的 `decision-model` 是 TypeSafe System One 决策模型（`/compatible-mode/v1/systemone`，仅返回 choice/noul/score，不生成文本），不能作为本对话主模型。
- 本地 Ollama：设置 `AI_CHAT_PROVIDER=ollama`（默认模型 `qwen2.5:1.5b`，可用 `AI_OLLAMA_CHAT_MODEL` 覆盖）；Embedding 始终固定走本地 Ollama，不随对话模型切换。
- 云端 DashScope 原生协议：设置 `AI_CHAT_PROVIDER=dashscope` 与 `AI_DASHSCOPE_API_KEY`（模型默认 `glm-5.4`，可用 `AI_DASHSCOPE_CHAT_MODEL` 覆盖），或启动参数 `--spring.profiles.active=dashscope` 使用 `application-dashscope.yml`。
- OpenAI 兼容 profile：`application-openai.yml`（`--spring.profiles.active=openai`）显式设置 `chat: openai`，与主配置默认选择器一致。

Spring AI 2.1.0 的实际选择器属性是 `spring.ai.model.chat`，取值 `ollama` / `dashscope` / `openai`（OpenAI 兼容通路的默认协议是 `openai` 对应的 Chat Completions，而非 `responses`）。配置里同时把 SAA 的 TTS、ASR、图像、视频、rerank、多模态与文本 embedding、OpenAI 的 embedding、image、audio、moderation、decision 全部设为 `none`：这些自动配置默认 `matchIfMissing=true`，在未设 `none` 时会在缺少云端 Key 的情况下装配失败。Embedding 选择器保留 `ollama`，为后续固定本地 embedding 预留，但当前无任何调用。

Spring AI 的自带重试已经关闭（`spring.ai.retry.max-attempts=1`、OpenAI `max-retries=0`），避免失败请求被隐式放大成多次等待与重复计费。重试由 `AiChatGateway` 统一控制：同一跳只对连接失败、超时、429/5xx 等瞬时失败重试，并受整条链总时长预算约束；熔断、半开探测、备用链切换与逐跳审计也在网关内完成。

### 3.3 向量库（Milvus，2026-12-17 选定）

- 选型与约束见 [ADR-0001](../docs/architecture/decisions/ADR-0001-milvus-vector-store.md)。当前已落地菜单菜品向量的同步与检索链路，向量读写统一走 Spring AI `VectorStore` 抽象，Milvus 集合 `ai_menu_vectors_v2` 是当前唯一菜单向量集合（换官方 embedding 模型时按 ADR-0001 的换模型约定切到 v2，v2 已完成全量重算与检索校验，旧集合 `ai_menu_vectors_v1` 已删除）；知识库 RAG、工单与长期记忆分别使用独立集合（见本节末两条与 §1）。
- Spring AI 2.1.0 的 Milvus starter 传递引入 `milvus-sdk-java 2.6.21`；服务端固定 **Milvus v2.6.28**（2.6 稳定线），避免使用 `latest`。
- 本地开发在 [docker-compose.yml](../docker-compose.yml) 的 `milvus` profile 中定义：`docker compose --profile milvus up -d milvus`。使用 Milvus 2.6.26+ 官方的**单容器 standalone** 启动参数（内嵌 etcd + 本地存储），只有 1 个容器；三容器（独立 etcd + MinIO + Milvus）只建议生产/多实例，profile 中未启用。
- 宿主机端口：`19530` 为 gRPC；`19091` 为容器内 `9091` 的健康检查/指标映射（避免与 order-service 的 `9091` 冲突）。内嵌 etcd 的 `2379` 不对外发布。数据卷 `order-system-cloud-milvus-data` 挂载到 `/var/lib/milvus`，容器重建不丢数据。Milvus 未开鉴权，只按本地开发默认暴露端口；非本机网络需加防火墙/鉴权或绑定回环地址。
- 集合配置：`spring.ai.vectorstore.milvus.*` 设置 `collection-name=ai_menu_vectors_v2`、`embedding-dimension=1024`、`index-type=HNSW`、`metric-type=COSINE`、`index-parameters={"M":16,"efConstruction":200}`、`initialize-schema=true`。维度对应本机已下载的本地 `qwen3-embedding:0.6b` 模型；更换 embedding 模型不能直接改现有集合维度，必须建新集合全量重建后切换。2026-12-18 换官方包时已按此约定切到 `ai_menu_vectors_v2`：需向 v2 全量重算后再切流，校验通过后删除 v1。
- 依赖加载说明：Spring AI 2.1.0 的 Milvus 自动配置只在 `spring.ai.vectorstore.type` 为 `milvus`（或不设）时生效。设置 `AI_VECTORSTORE_TYPE=none` 可跳过它；默认 `milvus` 时 `ai-service` 启动需要一个可连通的 Milvus，否则上下文初始化失败（因此如暂不启动 Milvus，请显式设为 `none`）。
- embedding 模型：`qwen3-embedding:0.6b`（1024 维，本机 Ollama 官方包；2026-12-18 由社区转包 `batiai/qwen3-embedding:0.6b` 切换而来，两者量化精度不同、向量空间互不兼容），服务启动时 `pull-model-strategy=never`，不会自动拉取。模型缺失时对话仍可用，但向量同步/检索会返回 `AI_503_05` / `AI_503_06`。
- 同步与检索顺序：向量同步先获取 Redis 租约，再读取 `ai_vector_document` 登记表与源端快照，先删除失效向量/登记行，再分批 delete-before-add 写入；检索直接调用 Milvus，不查登记表。`VectorStore` 不可用时服务仍可启动，相关接口按错误码降级。
- 元数据均为扁平标量字段（字符串 / 长整型 / 价格字符串），不嵌套对象、不写 null，便于 Milvus JSON 过滤与后续兼容。
- 换 embedding 模型 / 维度 / schema 时的重建、校验、切流与回滚步骤见 [AI_VECTOR_REBUILD_ROLLBACK.md](../docs/operations/ai/AI_VECTOR_REBUILD_ROLLBACK.md)；14 个 `ai.*` 指标对应的 Prometheus 告警规则与 Grafana 看板口径见 [AI_METRICS_ALERTING.md](../docs/operations/ai/AI_METRICS_ALERTING.md)。两者均为文档方案，未经真实 Prometheus/Grafana 与双集合回滚演练。
- **工单独立集合（P2-4）**：`ai.ticket.collection-name` 默认 `ai_ticket_vectors_v1`（可用 `MILVUS_TICKET_COLLECTION` 覆盖），由 `AiTicketVectorStoreConfig` 包装为 `TicketStore`；开关 `ai.ticket.enabled`（`AI_TICKET_ENABLED`），召回默认 `topK=5`、上限 `20`、相似度阈值 `0.35`、`recallMultiplier=4`（召回 `4*topK` 候选供 support-service 权限后过滤，上限 100）。工单与知识库集合均与菜单 `ai_menu_vectors_v2` 物理隔离。
- **长期记忆独立集合（P2-6）**：`ai.memory.long-term.collection-name` 默认 `ai_user_memory_v1`（可用 `MILVUS_USER_MEMORY_COLLECTION` 覆盖），由 `AiUserMemoryVectorStoreConfig` 装配为专用 `UserMemoryStore`；启动校验集合名不得与菜单、知识库、工单集合重名。向量 metadata 只含 `userId`、`memoryId`、`memoryType`、`contentHash` 等标量字段，召回过滤由服务端注入 `userId`，不与公共菜品/知识库索引混用。至此本服务共四套物理隔离集合：菜单 `ai_menu_vectors_v2`、知识库 `ai_knowledge_vectors_v1`、工单 `ai_ticket_vectors_v1`、长期记忆 `ai_user_memory_v1`。

## 4. 数据库与迁移

迁移脚本：`docs/database/migrations/ai_db/V1__create_ai_base_tables.sql`（基础表）、`V2__create_ai_vector_document_table.sql`（向量登记表）、`V3__create_ai_session_tables.sql`（会话三表）、`V6__create_ai_message_outbox.sql`（展示消息投递表）、`V7__create_ai_tool_call_log.sql`（工具调用日志）、`V18__add_scene_params.sql`（场景级参数）、`V19__seed_ticket_assist_scene.sql`（`ticket_assist` 场景与 Prompt v1 种子）、`V20__create_ai_user_profile.sql`（P2-5 画像快照表 + DML 授权）与 `V21__create_ai_user_memory.sql`（P2-6 长期记忆台账表 + DML 授权），目录属于 `ai_db`。**V20、V21 已于 2026-12-25 由 root 在开发库 `ai_db` 执行并核验**（`ai_service` 无 DDL 权限，需管理员账号执行）。脚本第一条可执行语句为 `SET NAMES utf8mb4;`，文件中所有中文注释已按 HEX 校验未双重编码。

| 表 | 用途 | 当前状态 |
|---|---|---|
| `ai_user_profile` | L2 用户画像快照：常点窗口 ID、口味中文标签、价格带、入模摘要（≤120 字）、版本与 `expires_at` | ✅ V20 已执行（2026-12-25）；用户 11 画像实测生成。表缺失时代码捕获 SQL 异常并降级用内存短缓存派生，不阻断对话 |
| `ai_user_memory` | L3 长期偏好记忆台账：`user_id`、`memory_type`（仅 `EXPLICIT_PREFERENCE`）、`content`、`source`（`USER_STATEMENT`/`BUSINESS_CONFIRMED`/`ADMIN`）、`content_hash`（同用户去重幂等）、`doc_id`、`status`（`PENDING`/`ACTIVE`/`DELETING`）；统一永久保存（V22 移除 `expires_at`）；唯一键 `(user_id, content_hash)` | ✅ V21 / V22 已执行（2026-12-25）；2026-12-25 端到端验证后测试数据已清理 |
| `ai_scene_config` | 场景编码、启停开关与场景级参数（超时、并发、每日配额、思考开关） | 种子行 `assistant`、`poetry`、`search_intent`、`ticket_assist`（enabled=1），`help_center`（enabled=0，待索引验收后启用）；V18/V19 已执行 |
| `ai_prompt_template` | Prompt 名称、版本、正文、状态 | 种子行 `assistant` v2、`poetry` v2、`search_intent` v3、`help_center` v1、`ticket_assist` v1（ACTIVE） |
| `ai_invocation_log` | 模型调用事实：场景、模型、Prompt 版本、token、耗时、状态、请求 ID | 空表，运行时写入 |
| `ai_feedback` | 用户对回答的赞/踩与原因 | 预建表，接口待后续实现 |
| `ai_vector_document` | 向量登记台账：集合、来源类型（菜单/知识库/`support_ticket`）与来源 ID、文档 ID、内容 hash、模型、维度、schema 版本 | V2 已执行；工单索引直接复用该表，无需在 `ai_db` 执行额外 DDL |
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

## 6. 验证状态（2026-12-25）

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
| 2026-12-25 决策收口（预算上限与思考模型接入） | ✅ `D-FALLBACK-KEY` 拍板云端备用模型日预算 ¥20/天（运维口径）；`D-PROMPT-GRAY` 思考开关按用户选择「接 DashScope 推理模型」落地 `ai.thinking.*` + 网关按场景动态选择思考跳，含 4 项网关路由单测与 4 项配置校验单测；`mvn -o -pl ai-service -am test` **220 项全通过**（1 跳过、0 失败）。⚠️ 思考模型真实 DashScope 思考调用需配置 `AI_THINKING_API_KEY` / `AI_THINKING_MODEL` 后运行验证；Prompt 灰度发布仍待拍板 |
| 查询理解与混合检索（2026-12-24） | ✅ `V17` Prompt v3 在本机 `ai_db` 执行（v3 ACTIVE）；`SearchIntentNormalizer` 原句价格/编号校正 + `AiSearchIntentServiceImplTest` 6 例 + `SearchIntentNormalizerTest` 10 例；Maven 定向测试 41 例全过；以新 fat jar 重启 `ai-service` / `search-service` 并经网关实测：自然语言查询返回 `HYBRID`、`degraded=false`，缓存命中约 0.26s，`15块以内不辣的鸡肉` 两页价格均 ≤15 元，窗口范围查询仅返回当前窗口菜品；⚠️ 本地 `qwen2.5:1.5b` 冷调用 3–12s，Ollama 闲置约 5 分钟卸载模型后首个请求可能短暂降级；无评测集 |
| 2026-12-25 运行期联调（P2-4 / P2-5 / P2-6 / P1-7 / D-EVAL） | ✅ 经用户授权启动 user/product/order/support/search/notification/ai/gateway 八个服务（`start_e2e_stack.py`，PID 见 `.local/e2e_service_pids.json`）并全部健康注册 Nacos。**P2-6**：`verify_p26_memory.py` 54/54 通过（写入/确认、去重不续期、10 个投毒样本、白名单 `AI_503_11`、双账号隔离、删除/越权/清空、注销内部清理、错误令牌 401），结果 `.local/verify_p26_result.json`。**P2-5**：修复状态值中文标签与 `/orders/{orderId}` 详情回查两处缺陷后，用户 11 画像生成 `微辣,少糖` 摘要并注入回答；`AiUserProfileServiceImplTest` 7 项通过。**P2-4**：经网关建 2 条软件工单、SYSTEM_ADMIN backfill（`scanned 3, changed 2, failed 0`）、similar 命中（相似度 0.9737、不含自身）、学生 403、草稿 `DRAFT` 生成且未自动发送、草稿可回读。**P1-7**：M007 改口后结果全部 `windowId=3`、M001 保留 15 元上限。**D-EVAL 改进**：Q070/Q079/Q002 无索引口味维度降级软过滤后均返回 10 条非空、`15块以内` 返回 10 条全部 ≤15 元（`HYBRID`/`degraded=false`）；结果 `.local/verify_gateway_features_result.json`。**评测复测**：离线基线（120 条）与真实网关 120 条复测结果见 `docs/features/ai/AI_EVAL_BASELINE_REPORT_2026-12-25.md`；⚠️ 本轮用 Maven 重新打包并重启了 ai-service，定向单测 `AiUserProfileServiceImplTest`（7 项）与 `AiUserMemoryServiceImplTest` 通过，未重跑全量测试套件；定时清理任务的跨日调度仍未等过一次运行期触发 |

## 7. 后续待讨论

1. **Milvus 后续接入**：选型已定（[ADR-0001](../docs/architecture/decisions/ADR-0001-milvus-vector-store.md)）；菜单向量入库、事件驱动增量同步、语义检索、工单集合与长期记忆集合已落地（见 §1、§2.3–§2.4、§2.9、§2.11），RRF 融合与实时回查在 `search-service` 落地，口味硬过滤已按固定口味建模开启；待做的是换 embedding 模型的自动化重建/回滚与检索权重调参（评测集已建，见 D-EVAL 报告）。
2. **记忆分层**：L1 会话上下文、压缩摘要、展示侧异步投递（2026-12-21 冒烟）与 L2 画像（P2-5）、L3 跨会话长期偏好记忆（P2-6，独立集合 `ai_user_memory_v1` + 强制 `userId` 过滤，默认关闭 + 白名单灰度，2026-12-25 端到端 54/54）均已落地；后续待做的是白名单逐步放量、对话内自动追问确认话术，以及把长期记忆用户控制入口接入学生端页面。
3. **P0/P1 后续**：S1-A 查询理解（单轮 + 多轮追问改写）与 S2 流式端点均已落地代码，多轮改写与 D-EVAL 评测集已完成真实网关验证（2026-12-25）；待做的是流式输出与知识库的运行期验证；助手只读工具、模型降级链、重试与熔断均已落地并通过运行期验证，待做工具参数语义准确性提升（换支持原生 function calling 的模型）与云端预算收口。
4. **后续场景清单**：全部候选 AI 场景（S1–S18）、优先级建议、明确不建议的用途与待决策项见 [`docs/features/ai/AI_SCENARIO_CATALOG.md`](../docs/features/ai/AI_SCENARIO_CATALOG.md)。
5. **文档同步**：设计文档中较早的版本矩阵与端口描述已落后于实际基线（Boot 4.2.0、9116），以本文与 `docs/operations/upgrade/SPRING_BOOT_4_UPGRADE.md` 为准；向量库选型已按 ADR-0001 更新，涉及 ES 向量的历史设计段落以 ADR 为准。
6. **记忆方案与后续决策**：会话上下文、展示侧双写、画像与长期记忆的分层设计、迁移清单与待拍板项（D3-3 ~ D3-6）见 [`docs/plans/ai/AI_MEMORY_PLAN.md`](../docs/plans/ai/AI_MEMORY_PLAN.md)；待拍板项见 [`AI_PENDING_DECISIONS.md`](../docs/features/ai/AI_PENDING_DECISIONS.md)。
