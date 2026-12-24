# AI 指标告警规则与看板说明（P1-11）

> 对应缺口：`P1-11 可观测指标与告警`。
> 指标来源：`ai-service/src/main/java/com/hbue/ordering/ai/support/AiMetrics.java`（Micrometer 注册 14 类 `ai.*` 指标），调用事实另落库 `ai_db.ai_invocation_log`。
> **状态说明**：指标代码与 `/actuator/metrics` 的 `SYSTEM_ADMIN` 放行已落地（2026-12-21 实测无令牌 401、管理员令牌 200 暴露 14 个 `ai.*` 指标）；本文给出可直接使用的 Prometheus 告警规则与 Grafana 看板口径，但**本机尚未部署 Prometheus / Grafana，以下规则未做真实抓取与触发验证**，需在监控体系落地后按实际 scrape 间隔与阈值校准。

## 1. 指标暴露与抓取方案

| 项 | 现状 / 方案 |
|---|---|
| 暴露端点 | `GET /actuator/metrics`、`GET /actuator/metrics/{name}` |
| 访问控制 | `AiSecurityConfig.java:79` 已对 `/actuator/metrics`、`/actuator/metrics/**` 要求 `hasRole("SYSTEM_ADMIN")`；`/actuator/health/**` 匿名放行，其余 `denyAll` |
| 抓取方式（推荐） | 内网专用抓取端口/管理网络开放 `actuator`，或 Prometheus `scrape_configs` 配置 `Authorization: Bearer <SYSTEM_ADMIN_TOKEN>` 复用现有端点；**不要把指标端点匿名暴露到公网** |
| 抓取间隔 | 建议 `15s`； Tap 类计数器用 `rate(...[5m])`，分位与 Gauge 用即时值 |
| 命名转换 | Micrometer Prometheus 命名约定：`.` → `_`，Counter 追加 `_total`，Timer 追加 `_seconds`（含 `_bucket`/`_sum`/`_count` 与 `quantile` 标签），Gauge 保留原名 |

> 待决策：监控抓取使用专用内网端口还是管理员令牌（D-监控暴露面）。无论哪种，都保持「指标只给监控/管理员、不给普通用户」的边界；用户维度排障走 `ai_invocation_log`，不作为指标标签。

## 2. 指标清单与标签口径

标签只使用低基数枚举（场景、提供方、模型、结果、错误码、范围、类型），**不含 `userId`、会话 ID 或查询词**，避免基数随用户量膨胀。`safe()` 将空标签归一为 `unknown`。

| Micrometer 指标 | Prometheus 序列 | 类型 | 标签 | 含义 |
|---|---|---|---|---|
| `ai.chat.calls` | `ai_chat_calls_total` | Counter | `scene, provider, model, result, error` | 一次用户请求的对话调用结果；成功 `error=none`，失败填错误码；成功/失败共用同一组标签键 |
| `ai.chat.duration` | `ai_chat_duration_seconds` | Timer（P50/P95） | `scene, result` | 模型调用耗时，发布 `quantile="0.5"` / `"0.95"` |
| `ai.chat.tokens` | `ai_chat_tokens_total` | Counter | `scene, type` | token 累计，`type=input/output/total`；用量为 0 时不登记 |
| `ai.model.attempts` | `ai_model_attempts_total` | Counter | `provider, model, result, retry` | 单次模型跳调用尝试；`retry=true` 表示同跳重试；与 `ai.chat.calls` 差值即重试与切备用的额外成本 |
| `ai.model.circuit.opens` | `ai_model_circuit_opens_total` | Counter | `provider` | 熔断打开次数 |
| `ai.model.circuit.skips` | `ai_model_circuit_skips_total` | Counter | `provider` | 因熔断被跳过的调用次数 |
| `ai.model.circuit.storage.failures` | `ai_model_circuit_storage_failures_total` | Counter | `provider` | 熔断状态（Redis）不可用次数 |
| `ai.quota.rejections` | `ai_quota_rejections_total` | Counter | `scope` | 配额拒绝，`scope=user/scene/global/unavailable` |
| `ai.concurrency.rejections` | `ai_concurrency_rejections_total` | Counter | `scope` | 并发限流拒绝，`scope=user/global/unavailable` |
| `ai.vector.search.calls` | `ai_vector_search_calls_total` | Counter | `api, result` | 向量检索调用，`api=menu/test` |
| `ai.vector.search.duration` | `ai_vector_search_duration_seconds` | Timer（P50/P95） | `api, result` | 向量检索耗时 |
| `ai.vector.search.hits` | `ai_vector_search_hits_total` | Counter | `api` | 向量检索命中条数（仅成功且 `hits>0` 时累加） |
| `ai.vector.sync.calls` | `ai_vector_sync_calls_total` | Counter | `result` | 全局菜单向量同步次数 |
| `ai.vector.sync.duration` | `ai_vector_sync_duration_seconds` | Timer（P50/P95） | `result` | 全局菜单向量同步耗时 |
| `ai.vector.sync.last.success.epoch.seconds` | `ai_vector_sync_last_success_epoch_seconds` | Gauge | — | 最近一次成功同步的 epoch 秒；`0` 表示本次启动后尚未成功；**失败时不推进**，用于「多久没成功」告警 |
| `ai.vector.sync.documents` | `ai_vector_sync_documents` | Gauge | — | 最近一次成功同步后集合内应存在的文档数 |

> 新鲜度 Gauge 仅在**全局**同步成功时推进（`AiVectorMenuServiceImpl.executeSync`），窗口级/菜品级增量不写这两个 Gauge，避免局部口径让总量与新鲜度失真。

## 3. Prometheus 告警规则（建议基线）

保存为 `prometheus/rules/ai-alerts.yml`，阈值按上线后真实流量校准。至少落地「模型不可用率上升」「全局配额接近上限」两条（P1-11 验收标准）。

```yaml
groups:
  - name: ai-service
    rules:
      # A1 模型不可用率上升（验收要求之一）
      - alert: AiChatFailureRateHigh
        expr: |
          sum(rate(ai_chat_calls_total{result="failure"}[5m]))
          / clamp_min(sum(rate(ai_chat_calls_total[5m])), 0.001) > 0.10
        for: 5m
        labels: { severity: warning, domain: ai }
        annotations:
          summary: "AI 对话失败率超过 10%（5 分钟）"
          description: "按 scene/provider/model/error 下钻 ai_chat_calls_total，确认是否单模型或单场景故障。"

      # A2 全局配额接近上限（验收要求之一；AI_GLOBAL_DAILY_TOKENS 默认 50000000）
      - alert: AiGlobalQuotaNearLimit
        expr: |
          sum(increase(ai_chat_tokens_total{type="total"}[24h])) / 50000000 > 0.80
        for: 10m
        labels: { severity: warning, domain: ai }
        annotations:
          summary: "AI 全平台当日 token 用量达到全局上限的 80%"
          description: "精确用量以 Redis ai:quota:global:{yyyy-MM-dd} 为准；接近上限将触发 ai.quota.rejections{scope=\"global\"}。"

      # A3 全局配额已触顶（拒绝开始）
      - alert: AiGlobalQuotaExhausted
        expr: increase(ai_quota_rejections_total{scope="global"}[5m]) > 0
        for: 2m
        labels: { severity: critical, domain: ai }
        annotations:
          summary: "AI 全局配额已耗尽，出现配额拒绝"
          description: "检查 AI_GLOBAL_DAILY_TOKENS 与用量趋势，必要时调整预算或等待次日重置。"

      # A4 对话 P95 延迟恶化
      - alert: AiChatP95LatencyHigh
        expr: ai_chat_duration_seconds{quantile="0.95", result="success"} > 20
        for: 10m
        labels: { severity: warning, domain: ai }
        annotations:
          summary: "AI 对话 P95 耗时超过 20 秒"
          description: "本地 Ollama 冷调用可达 3–12 秒，持续超阈值需检查模型卸载/负载与降级链。"

      # A5 熔断打开或大量跳过
      - alert: AiCircuitBreakerActive
        expr: |
          increase(ai_model_circuit_opens_total[5m]) > 0
          or increase(ai_model_circuit_skips_total[5m]) > 10
        for: 3m
        labels: { severity: warning, domain: ai }
        annotations:
          summary: "AI 模型熔断打开或跳过次数突增（provider={{ $labels.provider }}）"
          description: "结合 ai_model_attempts_total 与上游模型可用性排查；确认备用模型链是否接住流量。"

      # A6 熔断状态或配额依赖（Redis）异常
      - alert: AiDependencyUnavailable
        expr: |
          increase(ai_model_circuit_storage_failures_total[5m]) > 0
          or increase(ai_quota_rejections_total{scope="unavailable"}[5m]) > 0
          or increase(ai_concurrency_rejections_total{scope="unavailable"}[5m]) > 0
        for: 2m
        labels: { severity: critical, domain: ai }
        annotations:
          summary: "AI 依赖的 Redis（熔断状态/配额/并发槽位）不可用"
          description: "配额与并发不可用会直接拒绝请求（fail-closed），需优先恢复 Redis。"

      # A7 并发限流拒绝突增
      - alert: AiConcurrencyRejectionsHigh
        expr: |
          sum(rate(ai_concurrency_rejections_total{scope="global"}[5m])) > 0.5
        for: 5m
        labels: { severity: warning, domain: ai }
        annotations:
          summary: "AI 全平台并发限流拒绝持续发生"
          description: "检查 AI_GLOBAL_MAX_CONCURRENCY（默认 4）与在途请求；本地 Ollama 单实例不宜开大。"

      # A8 向量同步连续失败
      - alert: AiVectorSyncFailing
        expr: increase(ai_vector_sync_calls_total{result="failure"}[30m]) >= 2
        for: 5m
        labels: { severity: warning, domain: ai-vector }
        annotations:
          summary: "菜单向量同步近 30 分钟失败 2 次以上"
          description: "检查 product-service 内部快照接口、Ollama embedding、Milvus 与同步租约；失败时新鲜度 Gauge 不推进。"

      # A9 向量新鲜度超期（超过 25 小时无成功同步；每日对账 04:10）
      - alert: AiVectorSyncStale
        expr: |
          ai_vector_sync_last_success_epoch_seconds > 0
          and (time() - ai_vector_sync_last_success_epoch_seconds) > 90000
        for: 5m
        labels: { severity: warning, domain: ai-vector }
        annotations:
          summary: "菜单向量超过 25 小时未成功同步"
          description: "菜名变更可能未被新名称召回；检查定时对账任务与每日兜底扫描。"

      # A10 向量检索失败率上升
      - alert: AiVectorSearchFailureRateHigh
        expr: |
          sum(rate(ai_vector_search_calls_total{result="failure"}[5m]))
          / clamp_min(sum(rate(ai_vector_search_calls_total[5m])), 0.001) > 0.10
        for: 5m
        labels: { severity: warning, domain: ai-vector }
        annotations:
          summary: "向量检索失败率超过 10%（api={{ $labels.api }}）"
          description: "检查 Milvus 连通性、集合是否存在、embedding 模型是否可用；失败会收敛为 AI_503_05。"

      # A11 向量检索命中数长期偏低（潜在向量质量/阈值退化）
      - alert: AiVectorSearchHitsLow
        expr: |
          sum(rate(ai_vector_search_hits_total{api="menu"}[30m]))
          / clamp_min(sum(rate(ai_vector_search_calls_total{api="menu", result="success"}[30m])), 0.001) < 0.5
        for: 30m
        labels: { severity: info, domain: ai-vector }
        annotations:
          summary: "菜单向量检索平均每请求命中不足 0.5 条"
          description: "需结合 D-EVAL 评测集判断是 minSimilarity 阈值过高、向量退化还是商品数据减少。"
```

**口径备注**

- A2 用 `ai_chat_tokens_total` 的 24h 增量近似；精确全局用量与多退少补后的真实扣减以 Redis `ai:quota:global:{yyyy-MM-dd}` 为准。若需精确告警，可后续补一个读 Redis 全局计数的自定义 Gauge。
- A4 阈值取 20 秒是本地 `qwen2.5:1.5b` 冷调用可达 3–12 秒的宽松基线；切换云端模型后需重设。
- A9 的 `90000` 秒（25 小时）覆盖每日 `04:10` 对账周期并留出失败重试余量；`> 0` 条件排除「服务刚启动尚未首次同步」的误报。

## 4. Grafana 看板面板建议

面板按「对话链路 / 降级与熔断 / 配额与并发 / 向量链路」四行组织，统一 `job="ai-service"` 过滤，时间范围默认 `6h`：

| 行 | 面板 | 查询 | 视觉 |
|---|---|---|---|
| 对话链路 | 调用成功率（按 scene） | `sum by(scene) (rate(ai_chat_calls_total{result="success"}[5m])) / sum by(scene) (rate(ai_chat_calls_total[5m]))` | Stat / Time series，阈值 90% |
| 对话链路 | 调用量（按 scene / result / error） | `sum by(scene, result, error) (rate(ai_chat_calls_total[5m]))` | Stacked time series |
| 对话链路 | 耗时 P50 / P95 | `ai_chat_duration_seconds{quantile=~"0.5|0.95", result="success"}` | Time series，阈值线 20s |
| 对话链路 | token 消耗（按 scene / type） | `sum by(scene, type) (increase(ai_chat_tokens_total[1h]))` | Bar gauge |
| 降级与熔断 | 模型跳尝试 vs 用户请求 | `sum(rate(ai_model_attempts_total[5m]))` 与 `sum(rate(ai_chat_calls_total[5m]))` 对比 | Time series（差值即重试/切备用成本） |
| 降级与熔断 | 熔断打开 / 跳过 / 状态存储失败 | `rate(ai_model_circuit_opens_total[5m])`、`...skips...`、`...storage.failures...` | Time series，按 provider 分组 |
| 配额与并发 | 各类配额拒绝 | `sum by(scope) (rate(ai_quota_rejections_total[5m]))` | Stacked bar |
| 配额与并发 | 并发限流拒绝 | `sum by(scope) (rate(ai_concurrency_rejections_total[5m]))` | Stacked bar |
| 向量链路 | 同步成功率与耗时 P95 | `rate(ai_vector_sync_calls_total[5m])`、`ai_vector_sync_duration_seconds{quantile="0.95"}` | Time series |
| 向量链路 | 最近成功同步距今 | `time() - ai_vector_sync_last_success_epoch_seconds` | Stat，阈值 90000s，0 显示「尚未成功」 |
| 向量链路 | 集合文档数 | `ai_vector_sync_documents` | Stat |
| 向量链路 | 检索调用 / 命中 / 失败率 | `rate(ai_vector_search_calls_total[5m])`、`rate(ai_vector_search_hits_total[5m])`、失败率 | Time series，按 api 分组 |

## 5. 指标与日志的职责分离

- **指标**回答趋势与告警：成功率、P95、token 速率、拒绝与熔断计数、向量新鲜度；低基数、可聚合、长期留存。
- **日志与 `ai_invocation_log`** 回答单次排障：`requestId`、`traceId`、场景、提供方、模型、Prompt 版本、token、耗时、状态、错误码；用户维度与查询关联（hash）在此排查，不进指标标签。服务日志不记录输入正文与回答正文。
- 后续场景指标（工具调用失败率、事实校验通过率）待 P1-4 工具与事实校验能力扩展后再定义，不提前占用指标名。

## 6. 未验证项与后续动作

1. 本机未部署 Prometheus / Grafana，§3 规则与 §4 看板均为配置方案，**未完成真实抓取、告警触发与通知通道验证**。
2. 监控抓取暴露面（专用内网端口 vs 管理员令牌）待决策；决策后补充 `scrape_configs` 与告警通知（企业微信/邮件）配置。
3. A2 全局配额精确告警可补一个读 Redis 全局计数的 Gauge；D-EVAL 评测集落地后用其校准 A11 命中阈值。
