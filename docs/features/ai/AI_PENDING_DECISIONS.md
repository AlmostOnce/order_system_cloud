# AI 能力待决策项归档

> 文档性质：把缺口台账中**无法由开发自主收口、需用户拍板或外部资源**的项集中记录，避免每次逐条翻台账。
> 基线日期：2026-12-21；最近复核：2026-12-24（`D-SEARCH-CONSUME`、`D-CHAT-ROLE` 已由实现收口，见文末）。与 [`AI_CAPABILITY_GAPS.md`](AI_CAPABILITY_GAPS.md) §6.1 前置决策、§9 验证状态及 [`AI_GAP_STATUS_2026-12-23.md`](AI_GAP_STATUS_2026-12-23.md) 现状快照配套。
> 已能自主收口的项（熔断状态机、并发压测、会话压缩、越权链路、冒烟脚本、outbox 退避）见 [`冒烟记录 §8`](../../operations/smoke/AI_RUNTIME_SMOKE_2026-12-21.md)，不再列入本文。

## 决策项清单

| 编号 | 决策事项 | 阻塞的缺口 | 现状 | 需要用户提供的输入 | 建议 |
|---|---|---|---|---|---|
| D-CHAT-ROLE | `/api/ai/chat` 对话入口的角色范围 | P0-5、P1-3 | **2026-12-24 已收口**：用户拍板收紧为仅 `CUSTOMER`，`/ai/chat` 与 `/ai/chat/stream` 已加 `@PreAuthorize("hasRole('CUSTOMER')")`，非学生直接 403，不再产生必然失败的展示消息投递 | — | 已按 ① 执行：与学生端只承载 CUSTOMER 的边界一致；管理端 AI 能力以后另设通道 |
| D-FALLBACK-KEY | 云端备用模型的 Key 与预算 | P0-3 | 降级链/重试/熔断已实现并验证；`ai.fallback.enabled` 在 `application.yml` 默认已是 `true`，2026-12-23 已用百炼 `glm-5.4` 完成真实备用跳验证；2026-12-24 已在 `.env.example` 补齐 `AI_FALLBACK_*` 变量与注释（api-key 为空时链长仍为 1）；**云端日预算上限仍未定** | DashScope / OpenAI 兼容端点的日预算上限（D6） | 预算未定前保持按环境变量控制是否填写密钥；预算确定后写入运维说明 |
| D-ADMIN-UI | Vue 管理端 AI 页面接入 | P1-2、P2-1 | **2026-12-24 已收口**：反馈看板（`AiFeedbackView`）、知识库页（`KnowledgeBaseView`）与「AI 场景与 Prompt」页（`AiConfigView.vue`，场景参数编辑 + Prompt 版本管理）全部接入；管理端单测与类型检查通过；学生端不承载任何管理入口 | — | 已按建议实现，移入已收口清单 |
| D-RETENTION-D8 | 对话正文留存期限与合规 | P1-3、P2-3、P2-6 | **2026-12-24 已按建议落地**：正文仍按 7 天 TTL 存会话与摘要、展示消息落 `notification_db`；新增 `AiSessionCleanupTask`（`ai.memory.cleanup-cron`，每日 03:30 清过期会话与超期 outbox）、`AiChatRetentionTask`（`notification.chat.ai-retention-days` 默认 7 天，每日 03:15 清通知侧过期 AI 会话及消息/已读/outbox）与 `DELETE /api/ai/chat/history`（仅 `CUSTOMER`，联动清空 `ai_db` 与通知侧）；长期偏好记忆（独立用户集合）未实现 | 剩余：注销时清理范围（账号注销联动）与长期偏好存储合规（P2-6 未开工） | 已按「只存必要字段 + 保留期 + 删除入口」执行；长期偏好用独立 `ai_user_memory` 集合按 user_id 强隔离 |
| D-PROMPT-GRAY | Prompt 灰度发布与模板变量校验 | P1-2、P2-1 | 变量白名单校验、Prompt 30s 短 TTL 缓存与事务提交后失效、场景级超时/并发/每日配额/思考开关下沉（V18，本机 `ai_db` 已执行并接入运行时）已完成；`thinking_enabled` 仅落库与展示，模型层未接入；**剩余 Prompt 灰度发布** | 是否按用户/比例灰度、场景级成本预算、思考开关接入何模型与 token 计费口径 | 灰度与思考开关模型层接入待拍板后再做 |
| D-MEMORY-LAYER | 记忆分层 D3-1~D3-6 拍板 | P2-5、P2-6 | 近 N 轮会话 + 压缩摘要已落地并验证；用户画像摘要、跨会话长期偏好语义记忆仅设计 | 见 [`AI_MEMORY_PLAN.md`](../../plans/ai/AI_MEMORY_PLAN.md) §13 的 D3-1~D3-6 | 画像存 `ai_db` 结构化摘要；长期偏好用独立用户隔离集合，不混菜品公共索引；合规未定前不启动 P2-6 |
| D-EVAL | 评测集与通过标准（D7） | P1-7、P1-8、P2-2 | 查询理解（单轮）与 RRF 混合检索已落地并实测，但 50–200 条标注查询与纯向量基线仍未建立，抽取准确率与融合权重无法量化 | 50–200 条自然语言查询与人工标注期望菜品、回答质量评分口径 | 先建小规模评测集与纯向量基线，再调融合权重与抽取 Prompt；反馈接口待真实调用量后再看数据 |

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
- P1-7 单轮查询理解（2026-12-24 落地）：`POST /ai/search/understand`、V15–V17、意图缓存与降级、原句价格/编号校正；多轮追问改写与评测集仍待补。
- P1-6 流式端点、P1-9 事件驱动向量同步、P2-3 知识库 RAG 框架与场景、P2-2 反馈前端与管理端看板——运行验证尾巴见现状快照。

## 变更记录

| 日期 | 变更 |
|---|---|
| 2026-12-21 | 初稿：把无法自主收口的决策项集中归档，区分「待决策」与「已收口」。 |
| 2026-12-24 | 复核：`D-SEARCH-CONSUME` 已由实现收口并移入已收口清单；更新 `D-FALLBACK-KEY`（备用默认 `true`、百炼 `glm-5.4` 已验证、缺 `.env.example` 与预算）、`D-ADMIN-UI`（反馈/知识库页已接，Prompt/场景页未接）、`D-PROMPT-GRAY`（变量校验与缓存已完成）、`D-EVAL`（查询理解与 RRF 已落地，缺评测集）；同步补记 P1-7 单轮、P1-6、P1-9、P2-2、P2-3 进展。 |
| 2026-12-24 | 用户拍板 `D-CHAT-ROLE` 收紧为仅 `CUSTOMER`，已落地并收口；`/ai/chat` 与 `/ai/chat/stream` 加角色限制，管理端 AI 能力以后另设通道。 |
| 2026-12-24 | `D-RETENTION-D8` 收口：新增会话清理任务（`AiSessionCleanupTask` / `AiChatRetentionTask`）与 `DELETE /api/ai/chat/history` 清空入口，移入已收口清单。 |
| 2026-12-24 | `D-ADMIN-UI` 收口：Vue 管理端新增 `AiConfigView.vue` 与 `ai-config.ts`，V18 场景级参数下沉并接入后端，移入已收口清单；更新 `D-PROMPT-GRAY`（仅剩灰度与思考开关模型层接入）。 |
