# AI 能力待决策项归档

> 文档性质：把缺口台账中**无法由开发自主收口、需用户拍板或外部资源**的项集中记录，避免每次逐条翻台账。
> 基线日期：2026-12-21；最近复核：2026-12-24（`D-SEARCH-CONSUME`、`D-CHAT-ROLE` 已由实现收口，见文末）。与 [`AI_CAPABILITY_GAPS.md`](AI_CAPABILITY_GAPS.md) §6.1 前置决策、§9 验证状态及 [`AI_GAP_STATUS_2026-12-23.md`](AI_GAP_STATUS_2026-12-23.md) 现状快照配套。
> 已能自主收口的项（熔断状态机、并发压测、会话压缩、越权链路、冒烟脚本、outbox 退避）见 [`冒烟记录 §8`](../../operations/smoke/AI_RUNTIME_SMOKE_2026-12-21.md)，不再列入本文。

## 决策项清单

| 编号 | 决策事项 | 阻塞的缺口 | 现状 | 需要用户提供的输入 | 建议 |
|---|---|---|---|---|---|
| D-CHAT-ROLE | `/api/ai/chat` 对话入口的角色范围 | P0-5、P1-3 | **2026-12-24 已收口**：用户拍板收紧为仅 `CUSTOMER`，`/ai/chat` 与 `/ai/chat/stream` 已加 `@PreAuthorize("hasRole('CUSTOMER')")`，非学生直接 403，不再产生必然失败的展示消息投递 | — | 已按 ① 执行：与学生端只承载 CUSTOMER 的边界一致；管理端 AI 能力以后另设通道 |
| D-FALLBACK-KEY | 云端备用模型的 Key 与预算 | P0-3 | **2026-12-25 已拍板日预算上限 ¥20/天**：降级链/重试/熔断已实现并验证；`ai.fallback.enabled` 默认 `true`，2026-12-23 已用百炼 `glm-5.4` 完成真实备用跳验证；`.env.example` 已补齐 `AI_FALLBACK_*` 变量与注释（api-key 为空时链长仍为 1）。预算为**运维口径**：备用跳仅在主模型瞬时失败/熔断时触发，通过 DashScope 控制台日预算限额 + 环境变量是否注入 Key 控制，**代码侧暂无按金额硬限流**（如需代码级预算计数需另加 Redis 按提供方日预算累加并在 `AiChatGateway` 前置拦截） | — | 已拍板收口；部署时在 DashScope 控制台设 ¥20/天日预算与告警，开发期保持 `AI_FALLBACK_API_KEY` 为空 |
| D-ADMIN-UI | Vue 管理端 AI 页面接入 | P1-2、P2-1 | **2026-12-24 已收口**：反馈看板（`AiFeedbackView`）、知识库页（`KnowledgeBaseView`）与「AI 场景与 Prompt」页（`AiConfigView.vue`，场景参数编辑 + Prompt 版本管理）全部接入；管理端单测与类型检查通过；学生端不承载任何管理入口 | — | 已按建议实现，移入已收口清单 |
| D-RETENTION-D8 | 对话正文留存期限与合规 | P1-3、P2-3、P2-6 | **2026-12-24 已按建议落地**：正文仍按 7 天 TTL 存会话与摘要、展示消息落 `notification_db`；新增 `AiSessionCleanupTask`（`ai.memory.cleanup-cron`，每日 03:30 清过期会话与超期 outbox）、`AiChatRetentionTask`（`notification.chat.ai-retention-days` 默认 7 天，每日 03:15 清通知侧过期 AI 会话及消息/已读/outbox）与 `DELETE /api/ai/chat/history`（仅 `CUSTOMER`，联动清空 `ai_db` 与通知侧）；**2026-12-25 补齐长期偏好记忆（L3）**：`ai_user_memory` 台账 + 独立 Milvus 集合 `ai_user_memory_v1`，统一永久保存（三次拍板取消 90 天 TTL，V22 已移除过期字段，仅主动删除/清空与注销清理）；**2026-12-25 二次拍板解耦：清空对话历史不再联动删除 L3（只清对话，保留长期偏好）**，L3 由 `/ai/memory` 单独删除，账号注销仍跨服务清理台账+向量+画像（失败回滚重试） | — | 已全部落地；清空历史解耦已重打包重启并经网关复测通过（56/56） |
| D-PROMPT-GRAY | Prompt 灰度发布与模板变量校验 | P1-2、P2-1 | 变量白名单校验、Prompt 30s 短 TTL 缓存与事务提交后失效、场景级超时/并发/每日配额/思考开关下沉（V18，本机 `ai_db` 已执行并接入运行时）已完成；**2026-12-25 思考开关模型层已按拍板落地**：用户选定「`thinking_enabled` 接 DashScope 推理模型」，`ai.thinking.*` 配置 + 网关按场景动态选择思考跳（`enable_thinking=true`，思考 token 计入现有用量/配额/审计，失败回落主/备模型），默认关闭、密钥只从环境变量注入；**剩余 Prompt 灰度发布**（按用户/比例） | 是否按用户/比例灰度、场景级成本预算 | 思考开关已收口；灰度发布仍待拍板后再做 |
| D-MEMORY-LAYER | 记忆分层 D3-1~D3-6 拍板 | P2-5、P2-6 | **2026-12-25 已按推荐口径收口**：用户拍板 L3-C1 选 B（白名单灰度）、C2 选 B（显式表达+确认落库，禁止 `MODEL_INFERRED`）、C3 仅 `EXPLICIT_PREFERENCE`、C4/C5 先删除闭环后召回、C6 统一永久保存（三次拍板修订，原固定 90 天 TTL 取消）、L3-D5 保持按需惰性重算；V20（画像）与 V21（`ai_user_memory`）均已 root 执行核验；L2 画像运行期验证通过并修复订单中文状态与详情回查两处集成缺陷；L3 长期记忆真实网关端到端 54/54 通过（双账号隔离、投毒拦截、删除闭环、冲突优先） | — | 已落地并验证，移入已收口清单；详细口径与实现映射见 [AI_LONG_TERM_MEMORY_DECISIONS.md](AI_LONG_TERM_MEMORY_DECISIONS.md) §5、§6 |
| D-EVAL | 评测集与通过标准（D7） | P1-7、P1-8、P2-2、P2-4 | **2026-12-25 搜索链路基线已建立并实测**：建成 120 条标注查询（6 类含 20 条多轮）+ 纯向量基线，真实 `qwen2.5:1.5b`（120/120 JSON 解析成功）、纯向量 HitRate@10 94.17%、纯关键词 61.67%、生产默认 RRF 68.33%；Java 生产类对拍 3/3 通过；详见 [AI_EVAL_BASELINE_REPORT_2026-12-25.md](AI_EVAL_BASELINE_REPORT_2026-12-25.md)。**P2-4 工单分类误判率仍无评测（方案见 [AI_TICKET_CATEGORY_EVAL_PLAN.md](../plans/ai/AI_TICKET_CATEGORY_EVAL_PLAN.md)）** | 剩余待拍板/待输入：① 是否按报告推进索引 `FLAVOR:*` 等标签补齐或缺标签维度降级软过滤、`sliceRecheck` 过滤顺序与空集兜底、多轮窗口改口继承修复；② 工单分类评测前置需拍板**样本来源与人工真值标注口径**（开发库实测仅 3 条全 `PENDING` 工单，不能靠导出开发库凑样本；线上输入自带当前分类标签存在锚点泄漏，须用无锚点口径 A 评测，详见已修订的 [AI_TICKET_CATEGORY_EVAL_PLAN.md](../plans/ai/AI_TICKET_CATEGORY_EVAL_PLAN.md)）；商品口味与用户忌口的数据边界另见 [AI_TASTE_AND_AVOID_DATA_SOURCES.md](AI_TASTE_AND_AVOID_DATA_SOURCES.md)（已复核补严包含软过滤/排除失效边界与 L3 作用范围）；③ 运行期网关端到端复测待授权重启服务 | 不建议先调 RRF 权重（28 组网格极差 <0.84pp）；优先解决口味标签 0 覆盖导致的硬过滤空集（实测模型含 `FLAVOR:*` 的 25 条查询 100% 空集）；P2-4 分类上线后按「白名单命中率 + 人工采纳率/误判率」补评测 |

## 本轮已收口、不再列为决策

以下项此前标记为未校验或阻塞，已通过运行期证据、单测或实现收口，详见冒烟记录 §8、`AI_GAP_STATUS_2026-12-23.md` 与缺口台账 §9：

- P0-3 熔断状态机、半开探测、瞬时失败重试（真实 Redis 12 步演练 + 网关单测）；2026-12-23 百炼 `glm-5.4` 真实备用跳验证通过——云端日预算仍待 D-FALLBACK-KEY。
- P0-4 并发压测与配额边界（`AI_429_04`/`AI_429_03` + 精确记账）。
- P1-5/P1-3 会话压缩触发与摘要生成、outbox 确定性失败退避——压缩失败退避/瞬时恢复/租约互斥转入单测。
- P1-4 越权参数真实链路（诱导 prompt 未泄露、审计 user_id 恒为调用者）。
- P0-2 固定冒烟脚本 `scripts/ai-smoke-test.sh`（7/7 通过）——CI 集成仍需按 `AI_CI_SMOKE.md` 配置。
- **D-SEARCH-CONSUME（2026-12-24 收口）**：`search-service` 已接入 `/ai/vectors/menu/search` 做向量候选召回，与 ES 关键词路 RRF 融合并对当前页实时回查商品服务；`GET /search/products` 支持 `naturalQuery` 与 `windowId`，网关实测通过。剩余调参依赖 D-EVAL。
- **D-CHAT-ROLE（2026-12-24 收口）**：用户拍板收紧为仅 `CUSTOMER`；`AiChatController` 的 `chat` 与 `stream` 已加 `@PreAuthorize("hasRole('CUSTOMER')")`，新增 `AiChatControllerSecurityTest` 锁定；管理端 AI 能力以后另设通道。
- **D-RETENTION-D8（2026-12-24 收口）**：按建议落地清理任务与删除入口——`AiSessionCleanupTask`、`AiChatRetentionTask`、`DELETE /api/ai/chat/history`（仅 `CUSTOMER`）与学生端助手页「清空」入口；定向单测通过，运行期清空链路待验证。
- **D-ADMIN-UI（2026-12-24 收口）**：Vue 管理端接入反馈看板、知识库页与「AI 场景与 Prompt」页（`AiConfigView.vue`）；后端场景参数通过 V18 下沉并与管理端整行更新接口对齐；管理端单测与类型检查通过。
- P1-7 查询理解：单轮于 2026-12-24 落地（`POST /ai/search/understand`、V15–V17、原句校正）；多轮追问改写于 2026-12-25 落地并经真实网关验证（M007 改口到 3 号窗口、M001 保留 15 元上限均通过，`HYBRID`/`degraded=false`），评测集见 D-EVAL。
- **D-MEMORY-LAYER / P2-5 / P2-6（2026-12-25 收口）**：用户按推荐口径拍板后，V20 画像表与 V21 `ai_user_memory` 台账均已 root 执行核验；L2 画像运行期验证通过（修复订单中文状态与详情回查两处集成缺陷）；L3 长期记忆独立集合 `ai_user_memory_v1`、白名单灰度、防投毒、用户控制入口、清空历史与账号注销联动删除全部落地，真实网关端到端 54/54 通过。
- **D-RETENTION-D8 补充（2026-12-25，同日二次拍板解耦）**：长期偏好记忆统一永久保存（三次拍板取消 90 天 TTL，V22 已移除过期字段，仅主动删除/清空与注销清理）；清空历史已改为只清对话、保留 L3，L3 删除走 `/ai/memory` 单独入口与账号注销链路，注销清理失败回滚重试（已重打包重启并经网关实测：清历史保留 L3、单独清空与账号注销清理归零，56/56 通过）。
- **P2-4 / P2-5 运行期验证（2026-12-25）**：真实网关创建工单、回填工单向量、相似工单检索（相似度 0.97）、AI 草稿生成（DRAFT 未自动发送、可回读）、学生越权 403 均通过；画像生成与入模通过。
- P1-6 流式端点、P1-9 事件驱动向量同步、P2-3 知识库 RAG 框架与场景、P2-2 反馈前端与管理端看板——运行验证尾巴见现状快照。

## 变更记录

| 日期 | 变更 |
|---|---|
| 2026-12-21 | 初稿：把无法自主收口的决策项集中归档，区分「待决策」与「已收口」。 |
| 2026-12-24 | 复核：`D-SEARCH-CONSUME` 已由实现收口并移入已收口清单；更新 `D-FALLBACK-KEY`（备用默认 `true`、百炼 `glm-5.4` 已验证、缺 `.env.example` 与预算）、`D-ADMIN-UI`（反馈/知识库页已接，Prompt/场景页未接）、`D-PROMPT-GRAY`（变量校验与缓存已完成）、`D-EVAL`（查询理解与 RRF 已落地，缺评测集）；同步补记 P1-7 单轮、P1-6、P1-9、P2-2、P2-3 进展。 |
| 2026-12-24 | 用户拍板 `D-CHAT-ROLE` 收紧为仅 `CUSTOMER`，已落地并收口；`/ai/chat` 与 `/ai/chat/stream` 加角色限制，管理端 AI 能力以后另设通道。 |
| 2026-12-24 | `D-RETENTION-D8` 收口：新增会话清理任务（`AiSessionCleanupTask` / `AiChatRetentionTask`）与 `DELETE /api/ai/chat/history` 清空入口，移入已收口清单。 |
| 2026-12-24 | `D-ADMIN-UI` 收口：Vue 管理端新增 `AiConfigView.vue` 与 `ai-config.ts`，V18 场景级参数下沉并接入后端，移入已收口清单；更新 `D-PROMPT-GRAY`（仅剩灰度与思考开关模型层接入）。 |
| 2026-12-25 | `D-EVAL` 搜索侧离线基线落地：120 条标注查询、纯向量/纯关键词/RRF/规则对比实测与 28 组权重网格完成，Java 生产口径对拍测试 `SearchEvalJavaParityTest` 通过；报告见 `AI_EVAL_BASELINE_REPORT_2026-12-25.md`。剩余为口味标签覆盖/软过滤策略拍板、`sliceRecheck` 与窗口改口修复拍板、P2-4 工单脱敏样本评测及授权重启后的网关端到端复测。 |
| 2026-12-25 | `D-MEMORY-LAYER` 收口：用户按推荐口径拍板 P2-6；V20/V21 迁移 root 执行核验；P2-5 画像与 P2-6 长期记忆落地并通过真实网关端到端验证（P2-6 54/54）；`D-RETENTION-D8` 补齐 L3 清理联动；P2-4 相似工单与 AI 草稿闸门经网关验证。 |
| 2026-12-25 | `D-EVAL` 三项改进拍板并落地：无索引覆盖口味维度降级软过滤、`sliceRecheck` 先过滤后切片、多轮窗口改口继承修复；离线评测重跑与真实网关 120 条评测复测完成（见报告）。 |
| 2026-12-25 | 用户授权「随便给个上限」，`D-FALLBACK-KEY` 拍板云端备用模型日预算上限 ¥20/天（运维口径：DashScope 控制台限额 + Key 开关；代码侧无金额硬限流），收口并移入已拍板。 |
| 2026-12-25 | 用户拍板 `D-PROMPT-GRAY` 思考开关接入 DashScope 推理模型：`ai.thinking.*` 配置 + 网关按场景 `thinking_enabled` 动态选择思考跳（`enable_thinking=true`，思考 token 计入现有用量/配额/审计，失败回落主/备模型），默认关闭；`AiChatGatewayTest` 增 4 项 + `AiPropertiesThinkingTest` 4 项，ai-service 全量 220 项通过；仅 Prompt 灰度发布仍待拍板。 |
| 2026-12-25 | 应用户要求把第三、四点落成正式文档：新增 `docs/plans/ai/AI_TICKET_CATEGORY_EVAL_PLAN.md`（P2-4 工单分类评测方案）与 `docs/features/ai/AI_TASTE_AND_AVOID_DATA_SOURCES.md`（商品口味店主侧 / 用户忌口用户侧数据链路与边界）。均只写文档，未改代码、未导出数据。 |
| 2026-12-25 | 复核修订上述两份文档：口味/忌口文档补清「软过滤只救包含类、排除类因 `mandatoryTasteTags` 全空而静默漏排除」、L3 仅注入助手对话不影响搜索、`clearHistory` 连带清空 L3 及 `/ai/memory(/confirm)` 已就绪；工单评测方案更正开发库仅 3 条 `PENDING` 工单与 `category` 学生自选真值缺陷、当前分类锚点泄漏（拆口径 A/B）、线上相似参考与护栏复现、请求失败与空建议分母分离，前置改为拍板样本来源与人工真值标注；同步修正 `D-EVAL` 行交叉引用。 |
| 2026-12-25 | 按用户拍板落地轻量收口：清空历史与 L3 长期偏好解耦（`AiChatHistoryServiceImpl` 移除 `clearAll` 与依赖，保留 L3 长期有效，仅 `/ai/memory` 单独删除或账号注销清理）；学生端上线「偏好记忆」管理页并处理 `AI_503_11` 未开放态；管理端补上缺失的菜品规格弹窗与口味词表提示（`STALL_MANAGER` 可配规格）；本机 `.env` 开启 L3 灰度白名单 `11,20,24`。后端未运行 Maven，运行期生效需重打包重启 `ai-service`。 |
| 2026-12-25 | 经用户授权完成 Maven 定向测试（`AiChatHistoryServiceImplTest` 等 36 项通过）与 `ai-service` 打包（`BUILD SUCCESS`），重启 `ai-service`（新 PID 35580，L3 开启且灰度白名单 `11,20,24`，已注册 Nacos）；真实网关复测 `verify_p26_memory.py` 56/56 通过（清历史保留 L3 台账与 Milvus 向量、单独 `/ai/memory` 清空归零、账号注销强制清理），V18 场景参数与角色 403 回归 `verify_tail.py` 全部通过；同步回写上述文档状态。 |
