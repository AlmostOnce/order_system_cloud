# AI 能力缺口现状快照（2026-12-23，含 2026-12-24 复核更新）

> 文档性质：**现状快照 / 复核记录**。回答一个问题——截至 2026-12-23，缺口台账里哪些真的还没补、哪些其实已经补了但台账没更新、哪些补了但还留尾巴。
> 基线台账：[`AI_CAPABILITY_GAPS.md`](AI_CAPABILITY_GAPS.md)（正文状态停留在 2026-12-21）；待决策归档：[`AI_PENDING_DECISIONS.md`](AI_PENDING_DECISIONS.md)。
> 复核方式：**源码静态核对 + git 提交历史核对**。逐文件确认 `ai-service` 主源码、`search-service` 语义检索相关源码、`ai_db` 迁移脚本、CI 工作流与脚本、安全配置；对照 12-21 之后的提交（`e551509` 事件驱动同步、`d4726d4` 流式端点、`356480e`/`d286e35`/`56b821e` 知识库与场景等）。
> **验证边界**：本轮未运行 Maven 构建、未启动 Spring 上下文、未做真实模型调用与网关联调（项目约定禁止擅自运行 Maven）。因此下文「已实现」仅代表**代码路径存在**，不代表运行期已验证；「未验证」项一律如实标注，不以「代码写完」冒充「功能可用」。
> 编号沿用台账：`P0-x` / `P1-x` / `P2-x`；场景编号 `S1–S18` 沿用 [`AI_SCENARIO_CATALOG.md`](AI_SCENARIO_CATALOG.md)。本文不重新编号，只更新状态。

---

## 0. 一句话结论

P0 边界与上线底线基本补齐，P1 助手核心能力（只读工具 / 多轮记忆 / 流式 / 事件驱动向量同步）与 P2-3 帮助中心 RAG 也已落地。

**2026-12-24 复核更新**：P1-7 单轮查询理解（`POST /ai/search/understand`、Prompt v3 / V17、原句价格与编号校正）与 P1-8 RRF 混合检索（`search-service` 侧 ES + 向量融合 + 当前页实时回查）已落地并完成网关实测，P0-1 的消费方接入随之收口。至此**仍未动的只剩**：P1-7 的多轮追问改写与评测集（D-EVAL）、P2-4 相似工单、P2-5 用户画像、P2-6 长期记忆；另有流式/知识库/反馈端到端等运行验证尾巴与待拍板决策（`D-SEARCH-CONSUME` 已由实现覆盖，可收口）。

**另有一批「代码已就绪但未联调 / 未配告警 / 未接管理端」的工程尾巴**，以及 **6 个仍待用户拍板的决策项**（`D-CHAT-ROLE` 已于 2026-12-24 拍板收紧为仅 `CUSTOMER` 并落地收口）。

---

## 1. 状态口径

| 标记 | 含义 |
|---|---|
| **未实现** | 源码中不存在对应实现 |
| **已实现（未验证）** | 代码路径存在，但缺运行期证据 |
| **部分实现** | 有骨架但不满足设计目标，或缺必要约束 / 尾巴未清 |
| **台账过时** | 台账标「未实现」，但源码核实已落地，需回填台账 |

---

## 2. 仍标「未实现」、经核实确实还没做的

| 编号 | 缺口 | 核实结论 | 影响 |
|---|---|---|---|
| **P1-7（多轮部分）** | 多轮追问改写与评测集 | 单轮查询理解已于 2026-12-24 落地（见 §3）；`AiSearchIntentRequest` 仅接收单句 `query`，多轮指代改写与 50–200 条评测集（D-EVAL）仍未实现 | 单轮口语搜索已可用；「那 20 块以内呢」这类追问仍需用户重说完整条件，准确率缺少量化数据 |
| **P2-4** | S6 相似工单检索 | 完全未做：工单向量化、相似检索接口、分类标签、回复草稿人工闸门均未落地（源码检索无匹配） | 客服分流与回复草稿无法开始；重复问题识别缺失 |
| **P2-5** | 用户画像摘要 | 完全未做：无画像表、无结构化偏好采集 / 脱敏 / 失效策略、Prompt 无画像占位符。（`user-service` 的 `UserProfile*` 是账号资料，不是 AI 偏好画像） | 助手只能给通用建议；S3 推荐理由缺「为什么适合你」的依据 |
| **P2-6** | 跨会话长期偏好语义记忆 | 仅设计：用户隔离集合未建，写入 / 召回 / 删除策略未落地 | 合规风险最高，必须独立集合；与菜品公共索引混用会跨用户召回，生产无法回溯 |

> 2026-12-24 更新：原表中的 **P1-7（单轮查询理解）** 与 **P1-8（RRF 混合检索）** 已落地，见 §3；**P0-1 消费方接入** 随之完成，见 §4。

---

## 3. 台账标「未实现」、但源码核实**已经补齐**的（台账过时，需回填）

| 编号 | 缺口 | 已落地证据 | 仍留的尾巴 |
|---|---|---|---|
| **P1-7** | 查询理解（单轮） | 2026-12-24：`POST /ai/search/understand`（仅 `CUSTOMER`）、`AiScene.SEARCH_INTENT`、`SearchIntent` 与 `SearchIntentNormalizer`、V15/V16/V17 Prompt（v3 ACTIVE）、意图 Redis 缓存（24h、词表版本校验）、降级为空意图；服务端按原句确定性校正价格方向与窗口/分类编号 | 仅单轮，多轮追问改写未做；无评测集（D-EVAL）；本地 `qwen2.5:1.5b` 冷调用 3–12s，闲置卸载后首个请求可能降级 |
| **P1-8** | RRF 混合检索 | 2026-12-24：`search-service` 的 `ProductHybridSearchServiceImpl` + `RrfFusion` + `RealtimeProductLookup`；ES 关键词与向量双路召回、融合后当前页实时回查；网关实测 `HYBRID`、`degraded=false`、缓存命中约 0.26s、价格与窗口过滤生效；快照新增 `mandatoryTasteTags`（固定口味）并重建索引，口味硬过滤默认开启（包含用 `tasteTags`、排除只用 `mandatoryTasteTags`） | 无评测集与权重调参；Prompt 升版需手动清 `search:intent:*`；当前种子数据无固定口味菜品，排除过滤的真实命中待新数据验证 |
| **P1-6** | 流式输出 | `AiChatController.java:55` 新增 `POST /ai/chat/stream`（`produces = TEXT_EVENT_STREAM_VALUE`，返回 `SseEmitter`）；`AiChatEndpointServiceImpl` / `AiChatGatewayImpl` / `UsageCapturingChatModel` 支撑增量；学生端分片接收 + Nginx 转发已配（提交 `d4726d4`） | 真实部署、模型流式输出与真机联调未验证；思考增量协议已区分 `reasoning`/`content`，但思考 token 计费与断连中止的运行期行为未演练 |
| **P1-9** | 商品变更事件驱动向量重算 | `messaging/ProductVectorRefreshConsumer`：消费商品目录变更事件，按商品 / 窗口增量刷新，回查最新快照 + 内容哈希比对天然幂等；失败抛异常交 Broker 重投、耗尽进死信；每日全量对账兜底（提交 `e551509`） | 变更到可检索的时效 SLA 指标未定义；事件丢失靠对账补齐的演练未做 |
| **P2-3** | S13 帮助中心 / 规则问答 RAG | 知识文档上传登记 / 解析 / 切块 / 检索闭环（提交 `356480e`、`d286e35`）；`ai_knowledge_vectors_v1` 独立集合（`AiKnowledgeVectorStoreConfig`）；`help_center` 场景 `KnowledgeMode.REQUIRED`（无依据拒答）；V10 迁移 `ai_knowledge_document`、V11 种子 `help_center`；另加古诗场景 `poetry`（V13/V14） | 语料来源与更新机制、文档版本管理、答案引用追溯的运行期验证未做；规则类事实仍以业务服务为准的边界需在联调中确认 |

> 说明：P2-3 在 12-21 台账里还是「未实现」，但 12-21 晚间至 12-22 的提交已把知识库 RAG 框架与帮助中心场景落地，属于台账未跟上代码。回填时应把 P2-3 改为「部分实现（框架与场景已落地，语料治理与运行验证待补）」。

---

## 4. 已实现但**仍有明确尾巴**的（部分缺口）

| 编号 | 缺口 | 已完成 | 剩余尾巴 |
|---|---|---|---|
| **P0-1** | 检索实时性消费契约 | `ai-service` 检索命中含 `sourceType`/`snapshotAt`；`search-service` 新增 `SemanticProductSearchController` / `SemanticProductSearchService` / `AiMenuVectorClient`，调向量接口后回查商品主数据、跳过不可售、按范围再过滤（提交 `0890244`）；2026-12-24 混合检索统一走 `RealtimeProductLookup` 当前页实时回查，并完成网关实测 | 已收口；剩余为评测调参（口味硬过滤已于 2026-12-24 开启） |
| **P0-2** | 运行期验证 | 六服务冒烟通过；固定脚本 `scripts/ai-smoke-test.sh`（7/7）；CI 工作流 `.github/workflows/ai-smoke.yml` + `scripts/ai-ci-smoke.py` 已建 | CI 运行器 / 环境地址 / 令牌需按 `AI_CI_SMOKE.md` 配置后才能跑；outbox 瞬时失败恢复、云端通路未演练 |
| **P0-3** | 多模型降级链 / 重试 / 熔断 | 降级链、瞬时重试及 Redis 熔断与半开探测单测通过；2026-12-23 百炼 `glm-5.4` 真实调用和真实备用跳集成测试通过；用户确认真实 Redis 状态与数据库审计联动验证完成；2026-12-24 `.env.example` 补齐 `AI_FALLBACK_*` 变量与注释 | 云端日常预算上限待明确（D-FALLBACK-KEY） |
| **P0-5** | 权限与角色细化 | 管理接口方法级 `@PreAuthorize` + 审计；401/403 运行验证；测试向量来源隔离 + 显式清理 | 2026-12-24 已将 `/ai/chat` 与 `/ai/chat/stream` 收紧为仅 `CUSTOMER`（`@PreAuthorize("hasRole('CUSTOMER')")`，`AiChatControllerSecurityTest` 锁定），非学生直接 403，D-CHAT-ROLE 收口；管理侧 AI 通道以后另设 |
| **P1-1** | 测试覆盖 | 功能单测 94/94 通过（17 个测试类），覆盖对话 / 降级 / 配额 / 并发 / 工具 / 压缩 / 投递 / 向量同步检索 / 反馈 / 模板 | **未接 JaCoCo，覆盖率无法量化**；请求响应契约测试未补 |
| **P1-2** | 场景与 Prompt 体系 | 场景参数化（`AiScene` 现含 ASSISTANT / HELP_CENTER / POETRY / SEARCH_INTENT）；模板变量白名单校验 `AiPromptTemplateValidator`；Prompt 短 TTL 缓存 + 事务提交后失效；2026-12-24 V18 将场景级超时/并发/每日配额/思考开关下沉到 `ai_scene_config` 并接入配额、限流与网关超时（数值列 NULL 沿用全局默认） | **灰度发布未做**；`thinking_enabled` 仅落库与管理端展示，模型层尚未接入（D-PROMPT-GRAY） |
| **P1-3** | AI 消息留存与前端通道 | 复用 `notification_db` 会话 / 消息 + WebSocket；`ai_message_outbox` 定时投递带退避与租约；学生两轮对话落库验证；2026-12-24 落地清理任务与清空入口：`AiSessionCleanupTask`（每日 03:30，清过期会话与超期 outbox）、`AiChatRetentionTask`（每日 03:15，默认保留 7 天、每批 200、最多 10 批）、`DELETE /api/ai/chat/history`（仅 `CUSTOMER`）联动清空 `ai_db` 会话/outbox 与通知侧 AI 会话，学生端助手页新增「清空」入口；2026-12-24 重启 `ai-service` + `notification-service` 后经网关实测清空链路通过（返回删除数 1，`ai_session`/`ai_index`/`ai_event`/`outbox` 与通知侧 AI 会话/消息同步回收），并补 `notification_db/V15` 授权 `DELETE` | D8 清理任务与清空入口已按拍板落地并经运行期清空链路验证；租约互斥 / 瞬时恢复已转单测，未做真实运行演练 |
| **P1-10** | 向量集合隔离与重建 | 菜单 `ai_menu_vectors_v2` + 知识 `ai_knowledge_vectors_v1` 两个独立集合；登记表含 `collection_name`/`source_type`/`content_hash`/`embedding_model`/`schema_version`；旧 v1 登记已清理；2026-12-24 新增 [AI_VECTOR_REBUILD_ROLLBACK.md](../../operations/ai/AI_VECTOR_REBUILD_ROLLBACK.md)，明确换模型 `<collection>_rebuild` + 校验 + 切流 + 回滚流程、固定检索校验集与配置/账本契约 | 一键脚本与 CI 发布门禁未固化、双集合并存 + 回滚演练未做；用户记忆集合、工单集合未建；跨集合同步 / 清理职责未划分 |
| **P1-11** | 可观测指标与告警 | `AiMetrics` 注册 14 个 `ai.*` 指标；`/actuator/metrics` 已对 `SYSTEM_ADMIN` 放行（`AiSecurityConfig.java:79`）；2026-12-24 新增 [AI_METRICS_ALERTING.md](../../operations/ai/AI_METRICS_ALERTING.md)，给出 11 条 Prometheus 告警规则（含模型不可用率、全局配额接近上限两条验收项）与 Grafana 看板口径 | 本机未部署 Prometheus / Grafana，规则与看板未做真实抓取与触发验证；监控抓取暴露面待决策；工具失败率 / 事实校验通过率等后续场景指标未定义 |
| **P2-1** | Prompt / 场景管理接口 | 服务端管理接口就绪（场景列表 / 整行更新含场景级参数、Prompt 版本列表 / 新建 / 启用），`SYSTEM_ADMIN` 专属 + 审计 + 场景行锁串行化；2026-12-24 Vue 管理端新增 `AiConfigView.vue`（场景参数编辑 + Prompt 版本管理，管理端单测与类型检查通过），反馈看板与知识库页已接；2026-12-24 经网关实测 `GET /api/ai/admin/scenes`（V18 四字段回显）、`PUT /api/ai/admin/scenes/assistant` 覆盖与恢复默认、学生令牌 403 | **D-ADMIN-UI 已收口**；灰度未做；场景行锁并发压测未做 |
| **P2-2** | 反馈接口与汇总 | `POST /ai/feedback`（归属 / 状态校验 + 唯一键幂等）+ `GET /ai/admin/feedback/summary`；学生端赞踩 / 改评 + Vue 管理端汇总看板已接（提交 `a53c3bd` 及前端补充） | **真实部署端到端联调未验证**；真实数据积累需前端上线后才有意义 |

---

## 5. 待用户拍板的阻塞决策（原 8 项，D-SEARCH-CONSUME、D-CHAT-ROLE、D-RETENTION-D8、D-ADMIN-UI 已收口，余 4 项）

来源：[`AI_PENDING_DECISIONS.md`](AI_PENDING_DECISIONS.md)。这些项无法由开发自主收口，需用户拍板或提供外部资源。

| 编号 | 决策事项 | 阻塞缺口 | 建议倾向 |
|---|---|---|---|
| **D-CHAT-ROLE** | `/ai/chat` 角色范围 | P0-5、P1-3 | **2026-12-24 已收口**：用户拍板收紧为仅 `CUSTOMER`，`/ai/chat` 与 `/ai/chat/stream` 已加 `@PreAuthorize("hasRole('CUSTOMER')")`，非学生直接 403；管理端 AI 能力以后另设通道 |
| **D-FALLBACK-KEY** | 云端备用模型 Key 与预算 | P0-3 | 百炼 Key 已配置，`glm-5.4` 真实调用与备用跳验证通过；`ai.fallback.enabled` 在 `application.yml` 默认已是 `true`（api-key 为空时链长为 1），`.env.example` 未列 `AI_FALLBACK_*` 变量；云端日常预算上限待明确 |
| **D-SEARCH-CONSUME** | search-service 消费向量召回的融合方式 | P0-1、P1-8 | **2026-12-24 已由实现收口**：search-service 调向量接口取候选、ES 关键词路与向量路 RRF 融合、当前页实时回查；剩余调参依赖 D-EVAL |
| **D-ADMIN-UI** | Vue 管理端 AI 页面接入排期 | P1-2、P2-1 | **2026-12-24 已收口**：反馈看板（`AiFeedbackView`）、知识库页（`KnowledgeBaseView`）与「AI 场景与 Prompt」页（`AiConfigView`）全部接入；学生端不承载管理入口 |
| **D-RETENTION-D8** | 对话正文留存期限与合规 | P1-3、P2-3、P2-6 | **2026-12-24 已按建议落地**：`ai.memory.cleanup-cron`（每日 03:30）清过期 Spring AI 会话与超期 outbox；`notification.chat.ai-retention-days`（默认 7 天）定时清理通知侧过期 AI 会话及消息/已读/outbox；新增 `DELETE /api/ai/chat/history`（仅 `CUSTOMER`）与「清空」入口；长期偏好记忆仍未实现 |
| **D-PROMPT-GRAY** | Prompt 灰度与变量白名单、场景级参数下沉 | P1-2、P2-1 | 变量校验、短 TTL 缓存与场景级超时/并发/每日配额下沉（V18）已完成并经本机执行；`thinking_enabled` 仅落库与展示，模型层未接入；**剩余 Prompt 灰度发布** |
| **D-MEMORY-LAYER** | 记忆分层 D3-1~D3-6 | P2-5、P2-6 | 画像存 `ai_db` 结构化摘要；长期偏好用独立用户隔离集合；合规未定前不启动 P2-6 |
| **D-EVAL** | 评测集与通过标准（D7） | P1-7、P1-8、P2-2 | 查询理解与 RRF 融合已落地（2026-12-24），但 50–200 条标注查询与纯向量基线仍未建立，融合权重与抽取准确率无法量化 |

---

## 6. 建议推进顺序

1. **先清「验证尾巴」**（代码都在，只差联调 / 配置）：
   - 语义检索端到端 HTTP 联调（P0-1）
   - 反馈闭环真实部署联调（P2-2）
   - CI 工作流配置跑通（P0-2）
2. **再做不依赖新决策的工程项**：
   - JaCoCo 覆盖率度量（P1-1）
   - 指标告警规则 + 看板（P1-11）
   - ~~D8 留存清理任务（P1-3）~~：2026-12-24 已落地（`AiSessionCleanupTask`、`AiChatRetentionTask`、清空历史接口与学生端入口），运行期清空链路待验证
3. ~~**P1-7 查询理解**~~ / ~~**P1-8 RRF 融合**~~：2026-12-24 已完成单轮查询理解与 RRF 混合检索；下一步是建评测集（D-EVAL）后调参、补多轮追问改写。
4. **P2-4 / P2-5 / P2-6**：排在 D-MEMORY-LAYER 与 D-RETENTION-D8 拍板之后；**P2-6 合规未定前不开工**。
5. **灰度**：`D-ADMIN-UI` 已收口（管理端页面已接），`D-PROMPT-GRAY` 仅剩 Prompt 灰度发布与思考开关模型层接入待拍板。

---

## 7. 与既有文档的关系

- 本文是 **2026-12-23 的现状快照**，不替代 [`AI_CAPABILITY_GAPS.md`](AI_CAPABILITY_GAPS.md) 的逐项「现状 → 缺口 → 影响 → 方案 → 验收」台账结构。
- 台账中 P1-6 / P1-9 / P2-3 的「未实现」状态已被源码事实推翻，**回填台账时以本文第 3 节为准**。
- 待决策项以 [`AI_PENDING_DECISIONS.md`](AI_PENDING_DECISIONS.md) 为权威清单，本文第 5 节只做摘要与倾向。
- 记忆分层设计见 [`AI_MEMORY_PLAN.md`](../../plans/ai/AI_MEMORY_PLAN.md)；向量选型见 [`ADR-0001`](../../architecture/decisions/ADR-0001-milvus-vector-store.md)；运行期证据见 [`AI_RUNTIME_SMOKE_2026-12-21.md`](../../operations/smoke/AI_RUNTIME_SMOKE_2026-12-21.md)。

---

## 8. 变更记录

| 日期 | 变更 |
|---|---|
| 2026-12-23 | 初稿：基于源码静态核对 + git 提交历史，复核 12-21 台账。确认 P1-7 / P1-8 / P2-4 / P2-5 / P2-6 仍未实现；P1-6 / P1-9 / P2-3 已落地（台账过时需回填）；整理 11 项「已实现但留尾巴」与 8 项待拍板决策；给出推进顺序。本轮未运行 Maven / 未启动服务，运行期验证项如实标注 |
| 2026-12-24 | 复核更新：S1 查询理解（单轮）与 RRF 混合检索落地并经网关实测（`HYBRID`、`degraded=false`、缓存命中约 0.26s、价格与窗口过滤生效）；P0-1 消费方接入完成；P1-7/P1-8 从「未实现」移入 §3，P1-7 仍缺多轮追问改写与评测集；`D-SEARCH-CONSUME` 由实现收口；剩余待拍板决策 7 项；同步回填 `AI_CAPABILITY_GAPS.md`、`AI_PENDING_DECISIONS.md` 与 `ai-service/README.md` |
| 2026-12-24 | 用户拍板 `D-CHAT-ROLE` 收紧为仅 `CUSTOMER`：`AiChatController` 的 `chat` 与 `stream` 加 `@PreAuthorize("hasRole('CUSTOMER')")`，新增 `AiChatControllerSecurityTest`；P0-5 与 P1-3 相应尾巴收口，待拍板决策余 6 项 |
| 2026-12-24 | P1-3 / `D-RETENTION-D8` 收口：`ai-service` 新增 `AiSessionCleanupTask`、`AiChatHistoryService`、`DELETE /api/ai/chat/history`；`notification-service` 新增 `POST /internal/chat/ai-history/clear`、`AiChatRetentionTask` 与关联行清理；学生端助手页新增「清空」入口；定向单测通过，运行期清空链路待验证 |
| 2026-12-24 | P1-2 / P2-1 场景参数下沉与管理端页面：V18 给 `ai_scene_config` 增 `timeout_ms` / `max_user_concurrency` / `scene_daily_tokens` / `thinking_enabled`（本机 `ai_db` 已执行且幂等），后端接入配额、限流与网关超时，管理接口改 `PUT /ai/admin/scenes/{sceneCode}` 整行更新；`E:/oreder_sys_cloud_admin` 新增 `ai-config.ts`、`AiConfigView.vue` 与路由/侧栏/权限；后端 56 项与管理端 92 项测试、类型检查通过；`D-ADMIN-UI` 收口，`D-PROMPT-GRAY` 仅剩灰度与思考开关模型层接入 |
| 2026-12-24 | P1-10 / P1-11 运维文档：新增 `docs/operations/ai/AI_VECTOR_REBUILD_ROLLBACK.md`（换 embedding 模型重建/校验/切流/回滚 runbook）与 `AI_METRICS_ALERTING.md`（11 条 Prometheus 告警规则 + Grafana 看板口径）；均为文档/脚本方案，未经真实 Prometheus/Grafana 与双集合回滚演练 |
| 2026-12-24 | 运行期验证收口：重打包并重启 `ai-service`（PID 42232）/ `notification-service`（PID 34988），经网关实测 V18 场景参数 `GET/PUT`、清空历史链路（`DELETE /api/ai/chat/history`）、角色 403 与 `/actuator/metrics`；发现开发环境 `notification_service` 账号缺 `DELETE` 导致清空 503，补 `notification_db/V15__grant_service_delete.sql` 幂等授权并本机执行验证 |
