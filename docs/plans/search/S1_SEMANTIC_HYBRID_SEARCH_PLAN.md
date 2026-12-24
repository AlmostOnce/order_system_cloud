# S1 语义搜索与混合检索实施计划（P1-7 + P1-8）

> 文档性质：**实施方案**。把缺口台账中的 P1-7（S1-A 查询理解与多轮追问改写）和 P1-8（S1-B BM25 + 向量混合检索）拆成可执行、可验收、可回退的工程步骤。
> 编写日期：2026-12-24。
> 基线代码：`search-service`（ES 关键词搜索、联想、意图采集，`GET /search/products`、`GET /search/suggest`、`GET /search/products/semantic`）+ `ai-service`（Milvus 菜单向量同步/检索、服务内部助手工具 `searchMenu`）+ `product-service`（商品搜索 outbox 与快照接口）+ 学生端 `E:\order_system_cloud_user`（搜索页 `pages/search/search.uvue`、`api/search.uts`）。
> 关联文档：[AI 场景目录 §S1](../../features/ai/AI_SCENARIO_CATALOG.md#s1-语义搜索与查询理解)、[Spring AI 接入设计 §S1](../../features/ai/SPRING_AI_INTEGRATION.md#s1-语义搜索与查询理解p0)、[AI 能力缺口清单](../../features/ai/AI_CAPABILITY_GAPS.md)、[AI 缺口现状快照 2026-12-23](../../features/ai/AI_GAP_STATUS_2026-12-23.md)、[待决策项](../../features/ai/AI_PENDING_DECISIONS.md)、[搜索服务说明](../../services/search/SEARCH_SERVICE.md)、[ADR-0001 Milvus 选型](../../architecture/decisions/ADR-0001-milvus-vector-store.md)。
> **验证边界**：本文为设计/计划文档，编写时未运行 Maven、未启动服务、未调用真实模型或 Elasticsearch/Milvus；所有现状判断来自源码静态核对，所有新增内容均为待实施项。

---

## 1. 结论摘要

1. **目标形态**：学生搜索框继续使用 `GET /search/products`，在保留 ES 关键词检索的前提下增加一条可选的语义链路：**查询理解（ai-service）→ ES BM25 关键词召回 + Milvus 向量召回（ai-service）→ search-service 层 RRF 融合 → 商品实时回查 → 返回既有分页结构**。
2. **ES 不废弃**：ES 继续承担精确关键词、业务过滤、价格/口味结构化条件、输入联想、可用性兜底和搜索意图采集；向量库只负责语义候选召回。计划文档早先提过「ES 内建 dense_vector、不引入第二个向量库」，但后续 [ADR-0001](../../architecture/decisions/ADR-0001-milvus-vector-store.md) 已选定 Milvus 且 `ai-service` 已落地菜单向量同步/检索，本计划按**现有 Milvus 链路**实施，不迁移到 ES 向量字段。
3. **核心边界不变**：向量/ES 只提供候选与排序，价格、上下架、窗口/餐厅停用、分类归属等业务事实由商品服务实时数据决定；向量快照绝不直接作为价格或可售依据。
4. **降级优先**：查询理解超时/失败 → 原句直接走 ES 关键词；向量召回超时/失败 → 仅 ES 结果；ES 失败 → 尝试仅向量候选（仍需实时回查）；缓存/Redis 故障只影响加速，不影响可用性。
5. **前置工作**：先建评测集与基线（D-EVAL）；再实施 S1-A 查询理解；随后扩展 ES 索引的口味标签字段并实施 S1-B RRF 融合；最后学生端接入与灰度开关。

---

## 2. 现状核对（源码事实）

| 能力 | 当前事实 | 位置 |
|---|---|---|
| 学生端搜索入口 | 主页搜索框跳转 `pages/search/search`，搜索页调用 `searchProducts` / `suggestProducts` | `order_system_cloud_user/pages/home/home.uvue:1031`、`pages/search/search.uvue:150,479` |
| 学生端接口 | `GET /search/products?q&page&size&queryId`、`GET /search/suggest?keyword&limit`；前端**未调用**语义搜索接口 | `api/search.uts:68-72,151-153` |
| ES 关键词检索 | `ProductSearchServiceImpl.search` 使用 `bool_prefix` 多字段匹配菜名/描述/分类/窗口/餐厅，支持餐厅、窗口、分类过滤，分页；索引别名 `menu-products-current` | `search-service/.../ProductSearchServiceImpl.java:79-99` |
| ES 索引字段 | `MenuProductDocument` 含菜名、描述、价格、图片、分类、窗口、餐厅、位置、排序；**没有口味标签字段，也没有规格字段** | `search-service/.../document/MenuProductDocument.java:14-45` |
| ES 同步 | 商品服务 outbox → RocketMQ `product-search-refresh-v1` → 按菜品/窗口刷新 ES；每日对账与全量重建走别名切换 | `SEARCH_SERVICE.md`、`search-service/.../messaging/ProductSearchRefreshConsumer.java` |
| 输入联想 | ES 菜名前缀检索 + Redis 缓存/限频，非向量 | `ProductSearchServiceImpl.suggest:108-140` |
| 已存在语义接口 | `GET /search/products/semantic` 调 `ai-service` 向量检索后逐条回查商品、丢弃不可售、按当前范围过滤；仅标了 `CUSTOMER`，**没有前端或其他服务调用** | `SemanticProductSearchController.java:43-54`、`SemanticProductSearchService.java:43-79` |
| AI 助手搜菜 | `ai-service` 的 `AiReadOnlyTools.searchMenu` 直接调用内部 `AiVectorMenuService.searchMenu`，不经过语义接口 | `AiReadOnlyTools.java:221-234` |
| 向量检索能力 | `POST /ai/vectors/menu/search`；`ai-service` 用 Spring AI `VectorStore` + Milvus 集合 `ai_menu_vectors_v2`，embedding 为 Ollama `qwen3-embedding:0.6b`，1024 维；请求仅支持 `query/topK/minSimilarity/windowId/restaurantId/categoryId` | `AiVectorController.java:123-128`、`AiVectorSearchRequest.java`、`ai-service/application.yml:196-210` |
| 向量同步 | 商品变更事件驱动增量刷新 + 启动补偿 + 每日全量对账；`ai_vector_document` 登记表用于幂等差量 | `ProductVectorRefreshConsumer.java`、`AiVectorMenuSyncTask.java`、`AiVectorMenuServiceImpl.java` |
| 搜索意图采集 | 成功首屏的 `queryId` 异步上报 `recommendation-service`；与「查询理解」不是同一概念 | `SearchIntentRecorderImpl.java` |
| 查询理解 | **未实现**：无自然语言→`SearchIntent` 抽取、无缓存、无降级接口 | 缺口台账 P1-7 |
| 混合检索 / RRF | **未实现**：无 ES BM25 与向量融合逻辑，无评测基线 | 缺口台账 P1-8 |
| 管理端/网关 | 网关路由 `/api/search/**` 到 search-service；网关 `application.yml` 白名单与搜索链路无关 | `docs/nacos/`、`gateway-service` |

**需要明确的现状偏差**：

- `SPRING_AI_INTEGRATION.md` 的早期方案建议「ES 增加 `dense_vector`，不引入第二个向量库」；实际 ADR-0001 已选 Milvus 且向量链路已落地。本计划保留 Milvus 作为向量存储，不新增 ES 向量字段，避免两套向量同步和重建。
- 当前 `/search/products/semantic` 没有调用方，且请求/响应为独立语义接口；本计划将其语义能力**复用/收敛进混合检索链路**，是否保留该 HTTP 入口见 §15 待确认项。

---

## 3. 目标与非目标

### 3.1 目标

1. 自然语言查询（如「清淡不辣十五块以内」「来点热的」「窗口 3 有什么主食」）能稳定召回相关菜品，支持价格区间、口味标签、餐厅/窗口/分类约束。
2. 精确菜名/关键词查询不退化，仍由 ES BM25 保证；关键词与语义两路按 RRF 融合，权重与开关可配置。
3. 任一依赖（模型、Milvus、Redis、ES）异常时按既定降级顺序返回可用结果，不因 AI 故障阻断学生搜索。
4. 所有返回商品均为商品服务实时数据，下架/停用/价格变化不会因向量快照滞后而暴露。
5. 查询理解结果有缓存、可观测、有评测基线与回滚开关；新增逻辑遵守 `CUSTOMER` 权限边界。

### 3.2 非目标

- 不替换或删除 Elasticsearch；不做 ES `dense_vector` 迁移。
- 不做自由 Text-to-SQL、不做生成式回答式搜索（搜索页仍返回商品列表）。
- 不改变首页推荐（recommendation-service）排序与理由生成（S3）。
- 不构建用户画像或跨会话长期记忆（P2-5/P2-6）。
- 不做多语言/语音搜索（S16）。
- 不在学生端增加任何管理端入口。

---

## 4. 总体架构

```mermaid
flowchart LR
    U[学生端搜索页] -->|GET /api/search/products<br/>q / naturalQuery / 过滤 / 分页| G[gateway-service]
    G --> S[search-service]
    S -->|1. 可选：自然语言查询理解<br/>POST /ai/search/understand| AI[ai-service]
    AI -->|结构化 SearchIntent| S
    S -->|2a. BM25 + 过滤<br/>menu-products-current| ES[(Elasticsearch)]
    S -->|2b. 向量候选<br/>POST /ai/vectors/menu/search| AI
    AI -->|similaritySearch| MV[(Milvus ai_menu_vectors_v2)]
    S -->|3. RRF 融合 + 去重| S
    S -->|4. 实时回查 productId/windowId| P[product-service]
    S -->|5. 分页实时结果| G
    G --> U
```

**调用职责**：

| 步骤 | 负责服务 | 说明 |
|---|---|---|
| 输入校验与认证 | gateway + search-service | 仅 `CUSTOMER`；保留现有 JWT 与参数约束（`q` ≤80 字符等） |
| 查询理解 | `ai-service` | 独立接口，结构化输出 `SearchIntent`；超时/失败不阻断 |
| 关键词检索 | `search-service` | ES BM25 + 显式过滤条件 + 可选意图过滤 |
| 向量候选 | `ai-service` | 复用现有 `/ai/vectors/menu/search` 与 Milvus 集合；只返回候选定位与相似度 |
| 融合与排序 | `search-service` | RRF 在服务层完成；权重、k 值、候选池大小可配 |
| 实时回查 | `search-service` → `product-service` | 复用 `ProductSearchSourceClient.loadProductDocument`，过滤下架/不可售，使用实时字段构造结果 |
| 降级决策 | `search-service` | 按 §7.6 矩阵执行；失败写入指标与日志 |

---

## 5. 接口契约

### 5.1 对前端：扩展现有 `GET /search/products`

保留既有参数与响应字段，只做**向后兼容的可选扩展**，不新增独立学生搜索接口。

**请求参数**：

| 参数 | 必填 | 说明 |
|---|---|---|
| `q` | 条件必填 | 既有关键词；仅传 `q` 时完全走原有 ES 关键词路径。与 `naturalQuery` 同时存在时，`q` 作为关键词路的核心查询词优先保留 |
| `naturalQuery` | 条件必填 | 新增可选自然语言查询，最长 80 字符（与 `q` 一致）；`q` 与 `naturalQuery` 至少一个非空 |
| `restaurantId` / `windowId` / `categoryId` | 否 | 既有显式范围过滤；**显式参数优先于模型抽取的范围**，同时作为 ES 与向量路的过滤条件 |
| `page` / `size` / `queryId` | 否 | 既有分页与首屏意图采集参数；`queryId` 语义不变，混合检索首屏同样只采集一次 |

**行为矩阵**：

| 请求 | 开关状态 | 行为 |
|---|---|---|
| 仅 `q` | 任意 | 保持现有 ES 关键词搜索，行为零回归 |
| 传 `naturalQuery` | `search.hybrid.enabled=false` | 不调用模型与向量；由 `search-service` 将 `naturalQuery` 原句作为 `q` 走 ES 关键词（可为后续 S1-A 单独灰度，字段先兼容） |
| 传 `naturalQuery` | `search.hybrid.intent-enabled=true`、`hybrid-enabled=false` | 仅执行查询理解 + ES 检索（S1-A 阶段） |
| 传 `naturalQuery` | `search.hybrid.enabled=true` | 查询理解 → ES + 向量 → RRF → 实时回查 |
| 同时传 `q` 与 `naturalQuery` | 混合开启 | 关键词路以 `q` 为主（必要时拼接意图 `keywords` 增强），向量路以 `naturalQuery` 为查询；两路 RRF 融合，`q` 命中结果优先保留（权重可配，默认关键词 1.0、向量 1.0，关键词同分时优先） |
| 过滤范围非法/越权 | 任意 | 继续按现有校验规则拒绝；AI 抽取的 `windowId/categoryId` 不存在时丢弃该抽取条件而不是让整个搜索失败 |

**响应**：保持既有 `ProductSearchPageVO`（`keyword/page/size/total/items`）不变；可选追加以下只读字段（旧客户端忽略即可）：

- `searchMode`：`KEYWORD` / `INTENT` / `HYBRID` / `HYBRID_FALLBACK_KEYWORD` / `HYBRID_FALLBACK_VECTOR`，用于前端灰度观测与排障；
- `degraded`（boolean）；`degradedReason` 仅保留在服务端内部 `ResolvedIntent` 中排查，不返回给前端；
- 不把模型原始 JSON、Prompt 或内部异常信息返回前端。

> 若产品确认不需要响应扩字段，可仅通过日志/指标观测，响应保持完全不变；实现时以不破坏现有 UTS 解析为准。

### 5.2 新增（ai-service）：查询理解接口

供 `search-service` 内部调用（仍透传当前用户 `Authorization`，不新增匿名入口）：

```http
POST /ai/search/understand
Authorization: Bearer <当前学生令牌>
Content-Type: application/json

{
  "query": "想吃点清淡的，别太辣，十五块以内"
}
```

```json
{
  "code": "COMMON_200",
  "data": {
    "intent": {
      "keywords": ["清淡", "不辣"],
      "minPrice": null,
      "maxPrice": 15.00,
      "tasteTags": ["FLAVOR:LIGHT"],
      "excludeTasteTags": ["SPICE:LIGHT", "SPICE:MEDIUM", "SPICE:HOT"],
      "windowId": null,
      "categoryId": null
    },
    "degraded": false
  }
}
```

- 路径与安全：归入 `ai-service` 认证范围；方法级要求 `CUSTOMER`（或按现有 `@PreAuthorize` 体系允许的已认证角色），不返回给管理端页面；写审计豁免（只读查询）。
- 场景与配额：新增场景编码（建议 `search_intent`，`ai_scene_config` + `ai_prompt_template` 种子）；沿用 `ai-service` 配额/审计/降级机制；不占用学生 `assistant` 对话配额维度，成本单独可观测。
- 超时：`search-service` 侧调用超时默认 3 秒（可配）；超时、非 200、响应不合法统一按查询理解失败处理，回退原句关键词。
- 模型调用边界：输入只放用户查询与白名单词表，不放用户身份/订单信息；模型输出只解析为 `SearchIntent` 白名单字段，其他字段丢弃。

### 5.3 复用（ai-service）：向量候选接口

继续使用现有 `POST /ai/vectors/menu/search`，`search-service` 已有 `AiMenuVectorClient`：

- 请求：`query`（混合阶段传 `naturalQuery` 或改写后的查询）、`topK`（默认 30，可配上限不高于现有 `max-top-k`）、可选 `windowId/restaurantId/categoryId`（显式参数与校验后的意图条件合并，显式优先）、`minSimilarity` 使用配置默认值。
- 响应：只读取 `sourceType=menu_product`、`productId`、`windowId`、`score`；`snapshotAt` 仅用于日志/新鲜度排查，**不使用向量快照中的名称、价格、状态字段构造最终结果**。
- 价格区间与口味标签：当前向量请求 DTO 和 metadata 尚不支持价格/口味过滤，第一阶段在 `search-service` 实时回查时二次过滤并适当放大 `topK`；若评测发现召回截断明显，再扩展 `ai_vector_document`/Milvus metadata 增加 `price`、`tasteTags` 过滤字段（属于 P1-10 索引变更范围，需重建验证）。

### 5.4 实时商品回查

复用 `SemanticProductSearchService.search` 已有逻辑并抽为公共能力（如 `RealtimeProductLookup`）：

1. 按候选顺序（融合后）逐条调 `ProductSearchSourceClient.loadProductDocument(internalToken, windowId, productId)`；
2. 返回空列表 → 视为下架/窗口停用/不可售，跳过；
3. 返回多条、定位不匹配、下游失败 → 整个请求失败（不拿快照冒充实时数据，符合 P0-1）；错误码沿用现有业务异常规范；
4. 使用实时 `ProductSearchDocument` 字段构造结果；最后按显式/意图过滤条件再校验一次（窗口、餐厅、分类、价格区间、口味标签）；
5. 候选数量有上限，避免下游异常放大调用量；如需要可后续补批量回查接口，本期先复用现有单条接口。

---

## 6. `SearchIntent` 规范与校验

### 6.1 结构

```json
{
  "keywords": ["string"],
  "minPrice": 0.0,
  "maxPrice": 100.0,
  "tasteTags": ["SPICE:NONE", "FLAVOR:LIGHT"],
  "excludeTasteTags": ["SPICE:HOT"],
  "windowId": 1,
  "categoryId": 2
}
```

| 字段 | 类型 | 规则 |
|---|---|---|
| `keywords` | `List<String>` | 最多 8 项，每项 trim 后 1–20 字符；空项/重复项去除；无法抽取时为空，由原句兜底 |
| `minPrice` / `maxPrice` | `BigDecimal`（可空） | 必须 ≥ 0；夹取到配置上限（默认 1000 元）；`min > max` 时交换或丢弃非法端（建议：丢弃两端并记录）；保留两位小数 |
| `tasteTags` / `excludeTasteTags` | `List<String>` | 只能取受控词表编码；词表外值**静默丢弃**，不报错；同一标签同时出现于包含和排除时以排除为准并去重 |
| `windowId` / `categoryId` | `Long`（可空） | 必须为正整数；在 `search-service` 侧做存在性校验（查询当前有效窗口/分类或索引中是否存在），不存在则丢弃该过滤条件 |

### 6.2 口味词表来源与对齐

当前受控词表事实在 `recommendation-service` 的 `SpecificationPreferenceNormalizer`（包内私有常量）：

- 辣度：`SPICE:NONE` / `SPICE:LIGHT` / `SPICE:MEDIUM` / `SPICE:HOT`
- 糖度：`SUGAR:NONE` / `SUGAR:LOW` / `SUGAR:HALF` / `SUGAR:REGULAR`
- 温度：`TEMP:HOT` / `TEMP:WARM` / `TEMP:ROOM` / `TEMP:NO_ICE` / `TEMP:LESS_ICE` / `TEMP:REGULAR_ICE` / `TEMP:MORE_ICE`
- 风味：`FLAVOR:ORIGINAL` / `FLAVOR:LIGHT` / `FLAVOR:AROMATIC_SPICY` / `FLAVOR:SOUR_SPICY` / `FLAVOR:NUMBING_SPICY` / `FLAVOR:GARLIC` / `FLAVOR:SCALLION` / `FLAVOR:SAUCE` / `FLAVOR:CURRY` / `FLAVOR:CUMIN` / `FLAVOR:BLACK_PEPPER` / `FLAVOR:SALT_PEPPER` / `FLAVOR:FIVE_SPICE` / `FLAVOR:BARBECUE` / `FLAVOR:TOMATO` / `FLAVOR:SWEET_SOUR` / `FLAVOR:CHEESE` / `FLAVOR:SALTED_EGG_YOLK`

实施时先把该白名单提取为跨服务共享的只读词表（建议放到公共模块/`product-api` 常量或枚举，避免 `recommendation-service`、`search-service`、`ai-service`、`product-service` 各维护一份漂移）；`recommendation-service` 保留原逻辑并改为引用共享词表。AI 的 Prompt 也只提供该白名单，解析后再做一次白名单过滤。

> 注意：当前 ES 文档与向量 metadata 都不含 `tasteTags` 字段。S1-A 仅做查询理解时，口味标签尚无法做硬过滤；要满足「不辣」等排除条件的准确检索，必须完成 §7.3 的索引字段扩展（属于 S1-B 前置）。

### 6.3 缓存与降级

- 缓存键：`search:intent:{sha256(规范化查询文本)}`，规范化 = trim + 连续空白合并 + NFKC + 小写；缓存值包含 `SearchIntent` 与版本号（词表/ Prompt 版本变化时版本号递增自然失效）。
- TTL：24 小时；Redis 不可用时直接跳过缓存（不阻断查询，也不把缓存故障当成查询理解失败）。
- 只缓存成功解析且通过校验的结构化结果（含合法的空意图）；失败/超时不缓存，避免污染。
- 追问改写（多轮）：`search-service` 当前搜索接口无会话上下文，本期先实现单轮查询理解；多轮指代改写作为后续扩展点，预留核心结构化输出与校验逻辑复用（需要先确定搜索页是否保留上下文及留存边界，见 §15）。

---

## 7. 检索与融合实现

### 7.1 查询理解编排（search-service）

1. 校验请求参数（现有 Bean Validation + 服务层兜底）；
2. 若 `naturalQuery` 为空：原逻辑直接走 §7.2 关键词检索；
3. 若开关开启且 `Redis` 缓存命中：直接取 `SearchIntent`；
4. 否则带当前 `Authorization` 调 `POST /ai/search/understand`，超时/失败/非法响应 → `intent = null`，记录 `degradedReason=INTENT_FAILED`；
5. 对返回 `intent` 做 §6.1 二次校验与范围夹取、标签白名单过滤、窗口/分类存在性校验；
6. 将 `intent` 与显式请求过滤合并：显式 `restaurantId/windowId/categoryId` 优先；显式条件存在时忽略抽取的同类条件；
7. 继续进入检索/融合。

### 7.2 ES 关键词路（保留并增强）

- 在现有 `multi_match bool_prefix` 查询基础上：
  - 查询词：有 `q` 时以 `q` 为主，必要时追加 `intent.keywords` 作为 `should` 子句提升召回（不覆盖原 `q` 查询）；
  - 过滤：显式 `restaurantId/windowId/categoryId` + 校验后的 `intent.windowId/categoryId` + 价格区间（`range` on `price`，`minPrice` / `maxPrice` 含边界）；
  - 口味：完成 §7.3 后增加 `tasteTags` 的 `term`/`terms` 过滤：`tasteTags` 需命中（或按配置作为加分项），`excludeTasteTags` 用 `must_not` 排除。没有该字段前不得假装支持硬过滤。
- 排序：保持 ES `_score` 相关性排序；关键词结果用于 RRF 排名。
- 候选池：默认取 `topN = max(50, page * size * 2)` 且封顶（如 200），可配置；最终分页在融合与回查后进行。

### 7.3 ES 与向量口味标签字段扩展（S1-B 前置）

为支持口味过滤与后续评估，需要一次小的索引契约扩展：

1. 在 `product-api` 的 `ProductSearchDocument` 增加 `List<String> tasteTags`（可为空列表，规范化受控编码），由 `product-service` 在生成可售商品搜索快照时，从其规格组/选项按共享词表归一化生成（只归一化明确口味组与受控别名，未知自由文本不猜测，保持 `SpecificationPreferenceNormalizer` 现有保守语义）。
2. `search-service` 的 `MenuProductDocument` 增加 `@Field(type = FieldType.Keyword) List<String> tasteTags`；通过现有商品变更事件/全量重建流程写入。
3. 索引重建：沿用现有 `menu-products-*` 全量重建与 `menu-products-current` 别名原子切换流程（`POST /internal/search/rebuild`），不直接手改在线索引；旧索引观察后清理。
4. 向量侧若需按口味/价格过滤，再扩展 `AiVectorDocumentDO` 同步 metadata 与 Milvus 集合 schema（考虑 v3 集合 + 重建切换，遵循 P1-10 隔离/重建原则）；第一阶段可先不扩向量过滤，仅在实时回查时过滤。
5. 同步更新 `ProductSearchDocument` 相关调用方、测试替身与服务说明文档；不修改商品事实表结构。

> 若评审认为该扩展跨服务成本过高，可先上线 S1-A（只做查询理解+关键词增强），把口味硬过滤作为 S1-B 的明确前置，不以「文本关键词拼接」冒充口味标签过滤。

### 7.4 向量召回路

- 查询文本：`naturalQuery`（有 `naturalQuery` 时）否则 `q`；是否用 `intent.keywords` 拼成查询文本由评测决定，默认原句更能保留语义；
- 请求：`AiMenuVectorClient.Query(query, topK, windowId, restaurantId, categoryId)`；`topK` 默认 30（配置 `search.hybrid.vector-top-k`），显式范围过滤与意图范围按显式优先；
- 结果处理：只保留 `sourceType=menu_product`、有效 `productId/windowId`，去重键 `windowId:productId`，保留最高 `score` 作为排序依据；记录 `snapshotAt` 抽查新鲜度；
- 失败：超时/非成功响应/空响应结构 → 向量路标记失败，走降级（不将失败伪装为空命中）。

### 7.5 RRF 融合

标准 Reciprocal Rank Fusion：

```text
score(item) = Σ_path ( weight_path / (k + rank_path(item)) )
```

- `k` 默认 60（标准值，可配 `search.hybrid.rrf-k`）；
- 权重默认关键词 1.0、向量 1.0（`search.hybrid.keyword-weight`、`search.hybrid.vector-weight`）；评测后调参，不把权重写死；
- 仅在一路出现的条目也参与计算（缺失路不贡献分数）；
- 同分排序：关键词名次 → 向量名次 → 候选键（`windowId:productId`）字典序，保证分页稳定；
- 候选池：池大小按 `page*size` 计算并夹取到 `max-pool-size` 上限；**先按融合名次对候选键切片取当前页，再只回查当前页**，避免整池回查放大商品服务压力；超出候选池的页直接返回空列表；
- 结果条数：意图/混合模式下 `total` 返回候选键数量，翻页过程中口径不变；纯关键词路径仍返回 ES total。

### 7.6 降级矩阵

| 故障点 | 处理 | 返回 |
|---|---|---|
| 查询理解超时/5xx/模型配额耗尽/解析失败 | 使用空意图继续检索 | 纯意图模式 `KEYWORD`（`degraded=true`）或混合模式 `HYBRID`（`degraded=true`） |
| 意图缓存 Redis 异常 | 忽略缓存，正常走模型 | 正常结果 |
| 向量检索超时/5xx/Milvus 不可用/embedding 不可用 | 跳过向量路 | `HYBRID_FALLBACK_KEYWORD`、`degraded=true` |
| ES 候选检索失败但向量可用（且混合开关开启） | 跳过 ES，仅用向量候选 + 实时回查 | `HYBRID_FALLBACK_VECTOR`、`degraded=true`；若实时回查失败则请求失败 |
| 两路都失败 | 抛 `CommonErrorCode.SERVICE_UNAVAILABLE` | 503 错误响应，不伪造空结果 |
| 实时商品回查失败/数据不匹配 | 请求失败（不放过期快照） | 现有业务错误码 |
| 价格/口味字段尚未扩展完成 | 不启用对应硬过滤，开关关闭 S1-B | 按阶段开关控制 |

超时预算建议（可配，总目标 P95 ≤ 1.5s，最坏不超过网关/前端现有超时）：

| 环节 | 默认超时 |
|---|---|
| 查询理解调用 | 3000ms |
| 向量召回调用 | 1500ms |
| ES 查询 | 沿用现有客户端配置并限制候选池 |
| 实时回查 | 沿用现有 Feign 超时；总耗时受限 |

### 7.7 并发、限流与安全

- 复用 `search-service` 现有 JWT 校验与 `CUSTOMER` 权限；`naturalQuery` 同样限制长度与字符集，防止 Prompt 注入放大；
- 查询理解请求受 `ai-service` 现有配额/并发控制与审计约束，同时在 `search-service` 侧考虑按用户限频/缓存，避免搜索风暴放大模型成本；
- 透传的 `Authorization` 只用于调用 `ai-service`，不落日志；日志只记录 `queryHash`/长度、策略、耗时、降级原因，不打印用户完整查询正文与令牌；
- 模型抽取结果是不可信输入：所有字段经服务端校验/夹取/白名单，不允许直接拼 ES DSL 或 Milvus 表达式；ES DSL 使用 JSON 序列化参数拼装（沿用现有做法），过滤值走 `#{...}` 参数绑定/服务端校验；
- 中文注释按项目约定覆盖新增类/方法/关键字段及降级、缓存、兼容原因。

---

## 8. 配置、迁移与开关

### 8.1 配置项（建议命名，落地时以配置类为准）

| 配置 | 默认 | 说明 |
|---|---|---|
| `search.hybrid.enabled` | `false` | 总开关：向量召回 + RRF |
| `search.hybrid.intent-enabled` | `false` | 查询理解开关（可独立于 vector 灰度） |
| `search.hybrid.vector-top-k` | `30` | 向量候选数量 |
| `search.hybrid.rrf-k` | `60` | RRF 平滑常数 |
| `search.hybrid.keyword-weight` | `1.0` | 关键词路权重 |
| `search.hybrid.vector-weight` | `1.0` | 向量路权重 |
| `search.hybrid.keyword-pool-size` | `50` | ES 候选池 |
| `search.hybrid.max-pool-size` | `200` | 融合池硬上限 |
| `search.hybrid.intent-timeout-ms` | `3000` | 查询理解调用超时 |
| `search.hybrid.vector-timeout-ms` | `1500` | 向量调用超时（Feign 配置或包装超时） |
| `search.intent.cache-ttl-hours` | `24` | 意图缓存 TTL |
| `ai.search.intent.scene-code` | `search_intent` | ai-service 查询理解场景编码 |

- 配置加到 `search-service/src/main/resources/application.yml` 并补中文说明；需要 Nacos/环境变量覆盖时同步 `docs/nacos/` 对应配置文档（若该目录存在）。
- `ai-service` 新增 Prompt/场景种子迁移脚本：文件名按现有编号顺序（当前知识库相关迁移已到 V10–V14，实施时先查看 `docs/database/migrations/ai_db` 最新编号再顺延）；脚本第一条可执行语句必须是 `SET NAMES utf8mb4;`，UTF-8 无 BOM 保存，中文注释执行后用 `HEX(column_comment)` 核验。

### 8.2 不需要的改动

- 无需新增网关路由（复用 `/api/search/**`）；
- 第二数据库表不新增：意图缓存放 Redis；向量登记沿用 `ai_vector_document`；
- 不修改既有 `scenario` 对话接口与 `search_intent` 记录表（`recommendation-service` 的搜索意图采集仍按原样运行；注意它与查询理解 `SearchIntent` 命名不同，实现时避免类型混用）。

---

## 9. 模块与文件改造清单（计划）

| 模块 | 文件/位置 | 改动 |
|---|---|---|
| `search-service` | `controller/ProductSearchController.java` | 扩展 `GET /search/products` 参数（`naturalQuery` 可选）、参数校验与响应兼容 |
| `search-service` | `service/ProductSearchService.java` / `impl/ProductSearchServiceImpl.java` | 查询理解编排、ES 查询增强、向量候选调用、RRF 融合、实时回查与分页 |
| `search-service` | `client/AiMenuVectorClient.java` | 复用/按需扩展意图调用客户端（新增 `AiSearchIntentClient`） |
| `search-service` | `service/impl/SemanticProductSearchService.java` | 抽取实时回查能力供混合检索复用；评估保留/收敛旧语义控制器 |
| `search-service` | `document/MenuProductDocument.java`、索引重建/同步 | 增加 `tasteTags` 字段与映射；重建索引后切换别名 |
| `search-service` | 测试目录 | 单测覆盖查询理解失败降级、RRF 计算、去重、分页、缓存、过滤、回查失败、开关关闭 |
| `ai-service` | 新增 `controller/AiSearchIntentController.java`、service、DTO、Prompt/场景配置 | 实现查询理解接口、结构化校验、场景配额与审计、缓存复用（或由 search-service 缓存） |
| `ai-service` | `AiVectorMenuServiceImpl` 等 | 复用现有 `/ai/vectors/menu/search`；如需价格/口味 metadata 过滤，按集合 v3 重建方案扩展 |
| `product-service` / `product-api` | `ProductSearchDocument`、搜索快照构造、调用方 | 增加规范化 `tasteTags` 字段；通过现有 outbox 事件刷新 ES |
| `recommendation-service` / 公共模块 | `SpecificationPreferenceNormalizer` | 提取共享口味词表/枚举，保持既有归一化语义与测试不变 |
| 学生端 `order_system_cloud_user` | `api/search.uts`、`pages/search/search.uvue` | 搜索提交时传递 `naturalQuery`（与 `q` 规则按 §5.1），解析可选响应字段；不改 UI 文案堆叠 |
| 文档 | `SEARCH_SERVICE.md`、`AI_SCENARIO_CATALOG.md`、缺口台账/现状快照 | 完成后回填状态、配置、接口与验证记录 |

---

## 10. 评测方案（对应 D-EVAL）

### 10.1 数据集

新建离线评测集文件（建议放 `docs/plans/search/eval/` 或 `scripts/search-eval/`，实施时定），格式示例：

```json
[
  {
    "query": "清淡不辣 15 块以内",
    "expectedProductIds": [101, 102, 108],
    "notes": "价格与口味混合条件"
  },
  {
    "query": "鸡肉",
    "expectedProductIds": [201, 202],
    "notes": "精确关键词，不应被语义稀释"
  }
]
```

- 规模：50–200 条自然语言查询 + 人工标注期望菜品（不足可由现有菜品/历史搜索人工构造，避免使用真实用户隐私）；
- 覆盖：精确菜名/错别字/口语表达/价格区间/口味/窗口餐厅范围/无结果查询；
- 评测集与标注口径需用户/产品确认；不把评测数据写进生产数据库。

### 10.2 指标与对比组

| 组别 | 说明 |
|---|---|
| A. 纯 ES 基线 | 现有 `q` 关键词路径 |
| B. S1-A 查询理解 + ES | 抽取意图后拼装 ES 查询，不含向量 |
| C. 纯向量 | 现有向量排序 + 实时回查 |
| D. 混合（RRF） | 默认 1:1 权重、k=60 |

记录指标：Recall@5、Recall@10、MRR、无结果率、P50/P95 延迟、外部调用次数（模型/向量/商品回查）。验收门槛：混合组 Recall@K 不低于纯 ES 基线，精确关键词子集不退化（允许阈值由评测集确定），延迟满足 §7.6 预算。

---

## 11. 测试与验收

### 11.1 自动化测试（离线，不依赖真实模型/Milvus/ES 进程）

- 查询理解：合法 JSON、非法 JSON、超时/异常降级、字段夹取、标签白名单过滤、缓存命中/失效、Redis 异常；
- ES 查询构造：关键词/意图关键词合并、价格范围、口味包含/排除、显式过滤优先、参数转义；
- RRF：单路结果、双路去重、同分排序、权重/k 变化、分页稳定；
- 向量参数与响应校验：来源过滤、非法 ID、重复候选、失败降级；
- 实时回查：下架跳过、价格/状态取实时值、定位不一致失败、下游失败不返回快照；
- 开关矩阵：`hybrid.enabled=false` / `intent-enabled=false` 时行为与现有一致；
- 权限与契约：学生可调用，非学生/未登录 401/403 保持现有行为；`GET /search/products` 向后兼容旧参数响应。

### 11.2 运行期验收（需用户明确授权后执行）

按项目约定，未经授权不得运行 Maven、启动服务或执行构建；以下需另行授权并逐项记录证据：

1. 真实 ES 索引重建并核验 `tasteTags` 字段与别名切换；
2. 真实商品下架/改价/窗口停用后，语义与混合搜索均不返回失效商品、价格为实时值（补齐 P0-1 真实库变更验证）；
3. 真实模型查询理解调用、缓存命中（同一 query 只调用一次模型）、超时降级；
4. AI/Milvus 停服或超时场景下混合搜索退化为 ES 关键词且功能可用；
5. 评测集对比结果与延迟记录写入文档。

### 11.3 验收标准（对应缺口台账）

- 非法/词表外标签被丢弃且不报错；模型或 Milvus 不可用时搜索仍可用；
- 查询理解结果缓存生效，同一 query 不重复产生模型调用；
- 混合检索 Recall@K 不低于纯关键词基线（评测数据支撑），精确关键词无退化；
- 所有返回字段来自实时商品数据；无过期快照当价格/状态的路径；
- 开关关闭时既有搜索响应与性能零回归；
- 新增中文注释、迁移脚本编码、权限与降级逻辑符合 `AGENTS.md` 约定。

---

## 12. 实施阶段与任务清单

### 阶段 0：评测基线与决策（前置）

- [ ] 确认 D-EVAL 评测集范围与标注口径；建立 50–200 条查询集
- [ ] 确认 D-SEARCH-CONSUME：融合放 `search-service`、RQ 放 `ai-service`（本文默认方案）；确认 `/search/products/semantic` 去留
- [ ] 记录纯 ES 关键词基线与延迟数据
- [ ] 确认是否需要 `naturalQuery` 响应扩展字段与前端灰度方式

### 阶段 1：S1-A 查询理解 + ES 关键词增强（P1-7）

- [x] 提取共享口味词表（含现有词表对齐与回归测试）
- [x] `ai-service` 新增查询理解接口、场景/Prompt 种子迁移、结构化输出与白名单校验、配额/审计
- [x] `search-service` 新增意图客户端与缓存、字段校验/合并、降级逻辑、`naturalQuery` 参数与开关
- [x] ES 查询支持意图价格/关键词/标签过滤（标签硬过滤开关默认关闭）
- [ ] 单测与离线评测集对比（B vs A）：单测代码已补齐，但本轮修复后未运行 Maven；离线评测集对比未做

### 阶段 2：S1-B 混合检索（P1-8）

- [x] `product-api`/`product-service`/`search-service` 增加 `tasteTags` 快照与 ES 字段映射
- [ ] 通过现有重建/别名切换刷新 `menu-products-current`；按需评估向量 metadata 价格/口味过滤（集合重建流程）
- [x] 实现两路召回、RRF、去重、实时回查、分页与降级矩阵（2026-12-24 审查后补齐 ES 失败隔离、双失败 503、越界空页口径）
- [x] 补 RRF/过滤/降级/分页单测；配置项与开关文档化（单测代码已补，本轮未运行 Maven）
- [ ] 评测对比纯 ES、S1-A、纯向量、混合；按结果调权重与候选池

### 阶段 3：学生端接入、灰度与收口

- [x] 搜索页提交时传 `naturalQuery`（或与 `q` 并行），保持旧客户端兼容；仅按需展示结果，不加说明性文案（代码已改，未编译联调）
- [ ] 观察指标与降级日志，灰度开关逐步开启；必要时保留回滚（关开关即回原路径）
- [ ] 真实环境联调与验收记录（P0-1 真实库状态变更、降级演练、评测结果）
- [ ] 更新 `SEARCH_SERVICE.md`、缺口台账/现状快照与待决策项；清理/收敛无消费者的 `/search/products/semantic` 并说明去留（`SEARCH_SERVICE.md` 已更新；缺口台账与旧入口去留待收口）

---

## 13. 可观测性与日志

- Micrometer 指标（复用现有规范，不把 `userId` 当标签）：
  - `search.hybrid.requests`（mode、result、degradeReason）
  - `search.hybrid.duration`（分段耗时：intent / es / vector / fusion / recheck）
  - `search.intent.calls` / `search.intent.duration` / `search.intent.cache.hits` / `search.intent.fallbacks`
  - `search.vector.calls` / `search.vector.duration` / `search.vector.hits` / `search.vector.fallbacks`
  - `search.rrf.candidates`、`search.recheck.filtered`
- 日志：记录 `traceId`、`queryHash`、查询长度、模式、降级原因与耗时；不记录原始 `Authorization`、不记录完整用户查询正文（需要排障时用 hash 关联）。
- 告警建议：混合搜索降级率、查询理解超时率、向量检索失败率、P95 延迟超阈值；可结合 P1-11 的告警工作一起配置。

---

## 14. 权限、安全与边界

1. 仅 `CUSTOMER` 可调用学生搜索接口；`search-service` 继续校验 JWT，`ai-service` 接口不开放匿名访问；管理端不接该语义搜索入口。
2. 模型不得直接修改索引或业务数据；只输出结构化 `SearchIntent`，服务端校验后构造查询。
3. 模型不可信输入处理：所有模型返回值经过白名单/范围/存在性校验，不入 ES 原始 DSL，不拼 Milvus 表达式；查询文本通过参数/序列化处理，防止注入与 Prompt 注入。
4. 合规：查询正文与意图不写长期业务表；日志做脱敏（hash/长度）；缓存 TTL 24 小时并可在 Redis 失效；如后续做多轮追问改写，需先明确 D8 留存边界。
5. 成本：查询理解有缓存与配额/并发上限，开关可关闭；模型/向量调用失败不影响主搜索，避免重试风暴（调用方超时即降级，不做无限重试）。

---

## 15. 风险与待确认项

| 项 | 说明 | 建议/待定 |
|---|---|---|
| D-EVAL | 评测集 50–200 条与标注口径未定 | 先小规模人工构造，评测后再调参数 |
| D-SEARCH-CONSUME | 融合落点与接口消费方式；是否保留 `/search/products/semantic` | 默认按本文：融合在 search-service，语义控制器收敛/内部化，需拍板 |
| 口味标签索引扩展 | 当前 ES/向量无 `tasteTags`，跨 product-api/product-service/search-service 改造 | 作为 S1-B 前置独立评审；不扩展就只能做软查询，不宣称硬过滤 |
| 向量 metadata 过滤 | 价格/口味过滤在向量路目前只能实时回查后置过滤，候选截断可能漏召回 | 先放大 topK + 评测；必要时走集合版本重建 |
| 响应 `total` 与深分页 | 混合结果经过回查过滤，`total` 为候选键数且当前页可能少于 `size`；深页候选池有上限 | 已定口径：超出候选池返回空列表，`total` 与 `searchMode` 不变，不回退普通 ES 分页；学生端按 `hasMore` 判断 |
| 多轮追问改写 | 搜索页当前无会话上下文，D8 留存未定 | 本期先做单轮；后续按会话方案扩展，不存原始查询长期留痕 |
| 原文档冲突 | `SPRING_AI_INTEGRATION.md` 的 ES dense_vector 建议与 ADR-0001/现状 Milvus 不一致 | 以本计划和 ADR-0001 为准，回填文档时注明 |
| 缓存位置 | 意图缓存放 search-service Redis 还是 ai-service 复用 | 建议 search-service（与调用方/超时/版本控制一致），实现前在评审确认 |

---

## 16. 变更记录

| 日期 | 变更 |
|---|---|
| 2026-12-24 | 初稿：基于源码核实现状，明确 ES 保留、Milvus 复用、查询理解 + RRF 融合方案、`SearchIntent` 校验与口味标签索引前置、接口契约、降级矩阵、评测与阶段任务、风险与待确认项。本轮仅新增文档，未运行 Maven/未启动服务/未做运行期验证 |
| 2026-12-24 | 实施回填：完成共享契约、`search_intent` 场景与查询理解接口、意图缓存与校验、ES 查询增强、向量召回 + RRF 融合 + 实时回查编排、`naturalQuery` 参数与响应扩展、配置开关与 V15 迁移；新增 32 个单元测试并通过 Maven 编译与单测。运行期验收、评测集与学生端接入仍未执行 |
| 2026-12-24 | 静态审查修复与学生端接入：修复空查询 500、ES 候选召回无隔离、深页回退口径突变、向量候选绕过口味规则（开关开启时）、模型抽取编号/价格字符串解析错误、查询理解系统提示漏拼 `inputGuard.systemPrompt` 安全后缀、Prompt v1「不辣」排除方向错误等问题；新增 V16 升 Prompt 至 v2 并在本机 `ai_db` 执行核验；`AiSearchIntentResponse`/`IntentResponse` 增加 `promptVersion`，缓存记录 `CachedIntent.promptVersion`（仅追溯）；学生端 `search.uts`/`search.uvue` 接入 `naturalQuery` 与 `hasMore`；同步单测与文档。**本轮未运行 Maven、未重启服务、未重建索引，改动未提交。** |
---

## 17. 实施状态回填（2026-12-24 后端实施轮）

本轮按「后端 S1-A + S1-B 全链路」范围实施，已完成代码与单元测试，**运行期验收尚未执行**。

### 已完成

| 阶段 | 内容 | 落点 |
|------|------|------|
| 共享契约 | `SearchIntent` 记录与 `SearchIntentNormalizer` 归一化器；口味词表由 `TasteTagVocabulary` 单点维护 | `product-api` 的 `api/dto`、`api/support` |
| S1-A（ai-service） | `search_intent` 场景、`POST /ai/search/understand`、结构化输出解析与白名单过滤、配额与审计、错误码 `AI_503_09` | `AiSearchIntentController`、`AiSearchIntentServiceImpl`、`AiScene`、`AiErrorCode` |
| S1-A（search-service） | 意图客户端、Redis 意图缓存（24 小时、带词表版本）、意图校验与降级 | `AiSearchIntentClient`、`SearchIntentResolverImpl` |
| S1-A（ES） | 意图关键词作为 `should` 子句、价格区间过滤、候选池召回、窗口与分类存在性校验 | `ProductSearchServiceImpl` |
| S1-B | 向量候选召回、RRF 融合、融合后实时回查与过滤、越界空页 | `ProductHybridSearchServiceImpl`、`RrfFusion`、`RealtimeProductLookup` |
| 接口 | `GET /search/products` 新增 `naturalQuery`；响应新增 `searchMode`、`degraded` | `ProductSearchController`、`ProductSearchPageVO` |
| 配置 | `search.hybrid.*`、`search.intent.*` 与对应 Feign 超时；运行时默认 `enabled=true`、`intent-enabled=true`、`taste-filter-enabled=true`；意图超时默认 20s、向量超时默认 3s | `search-service/application.yml`、`.env.example` |
| 迁移 | 场景与 Prompt 种子（V15）；Prompt v2 修正不辣方向与编号规则（V16）；Prompt v3 改正面少样本示例（V17，v3 ACTIVE、v1/v2 ARCHIVED，均已在本机 Windows `ai_db` 执行并核验） | `docs/database/migrations/ai_db/V15__seed_search_intent_scene.sql`、`V16__update_search_intent_prompt_v2.sql`、`V17__update_search_intent_prompt_v3.sql` |
| 测试 | 归一化 10 例、RRF 6 例、意图解析 7 例、混合编排 12 例、查询理解 6 例（经 Maven 定向执行通过） | `product-api`、`search-service`、`ai-service` |
| 学生端 | `searchProducts` 支持 `naturalQuery` 并解析 `searchMode`/`degraded`；搜索页传 `naturalQuery`、按 `hasMore` 控制加载更多，无新增解释文案 | `order_system_cloud_user/api/search.uts`、`pages/search/search.uvue`（未编译联调） |

### 与计划书的差异

1. **口味词表位置**：计划建议放在公共模块或 `product-api` 常量，实际放在 `product-api` 的
   `com.hbue.ordering.product.api.support.TasteTagVocabulary`，`recommendation-service` 的
   `SpecificationPreferenceNormalizer` 改为委托调用，既有归一化行为与测试不变。
2. **意图缓存位置**：按计划放在 `search-service`（Redis），键为 `search:intent:{sha256(归一化查询)}`，
   缓存值带词表版本，版本不符自动失效。另记录 `promptVersion` 仅供追溯：命中缓存时不调用 ai-service，
   Prompt 升版不会自动击穿缓存，需删除 `search:intent:*` 或等 TTL 到期。
3. **回查范围与深分页**：融合后只对**当前页**候选做实时回查，而不是整池回查——整池回查会把商品服务
   调用量放大到候选池规模。代价是该页条数可能少于 `size`。翻页超出候选池时返回空列表并保持 `total`（候选键数）
   与 `searchMode` 不变，**不再**回退无过滤的普通 ES 分页（原计划 §7.6 回退方案已废弃，避免口径突变与丢过滤）。
4. **口味硬过滤开关**：新增 `search.hybrid.taste-filter-enabled`，2026-12-24 建模细化后默认开启。快照新增
   `mandatoryTasteTags`（固定口味）：某个启用规格组的全部选项都识别且归一化为同一标签时，该标签进入固定口味，始终是
   `tasteTags` 的子集。包含过滤使用 `tasteTags`，排除过滤只使用 `mandatoryTasteTags`，因此同时可选不辣/特辣的菜不会再被
   「排除 `SPICE:HOT`」误杀；开启开关后实时回查与 ES 执行同一套包含/排除规则，且索引已按新映射全量重建。
5. **向量候选上限**：计划写的默认 30 与 AI 服务 `max-top-k=20` 冲突，实际默认 20，并在调用前夹取。
6. **语义开关整体关闭时的行为**：`naturalQuery` 原句直接作为关键词走 ES，不调用模型与向量，
   与计划的行为矩阵一致。

### 尚未完成

- 学生端 `search.uts`/`search.uvue` 已静态接入，但未做 HBuilderX/uni-app 编译与真机验证；联调前需在 HBuilderX 重新运行学生端，
  确保请求实际携带 `naturalQuery`（只传 `q` 时服务端按纯关键词检索）。
- 运行期验收（计划 §11.2）已覆盖网关链路、缓存命中与向量召回；2026-12-24 已用新映射全量重建 ES 索引并切换别名，
  核验 `tasteTags` / `mandatoryTasteTags` 均为 keyword 字段且文档已写入（75 条），口味硬过滤已开启；AI 停服时的降级演练尚未执行。
  `search.hybrid.enabled`、`search.hybrid.intent-enabled` 与 `taste-filter-enabled` 运行时均已默认开启。
- 评测集与对比结论（计划 §10）：50–200 条标注数据未建立，Recall@K 与延迟对比没有数据支撑，
  权重与候选池仍是初始值。
- `/search/products/semantic` 旧语义入口的去留未决：当前仍保留，与混合检索共用实时回查组件。
- 开关开启、超时调整与 Prompt v3 等后续改动尚未提交。

### 本地联调补充记录（2026-12-24 开启开关实测轮）

1. **开关与超时默认值**：`search-service/application.yml` 与 `.env.example` 中 `SEARCH_HYBRID_ENABLED`、`SEARCH_HYBRID_INTENT_ENABLED`
   默认改为 `true`；意图超时（Feign `searchAiSearchIntentClient.readTimeout` 与 `intent-timeout-ms`）默认 20000ms，
   向量超时（`searchAiMenuVectorClient.readTimeout` 与 `vector-timeout-ms`）默认 3000ms。`taste-filter-enabled` 当时保持 `false`，
   随后在同日口味建模细化后改为默认 `true`（见第 5 条）。
   超时放宽原因：本机 CPU 运行 `qwen2.5:1.5b` 冷调用实测接近 12 秒（曾以 12s 超时仅差 0.02 秒失败），向量热调用约 0.05–0.11 秒。
2. **Prompt v3（V17）与原句确定性校正**：`qwen2.5:1.5b` 对负面禁令存在反向诱导，Prompt v3 改用正面规则加 5 组「查询/JSON」示例，
   口味方向抽取明显改善；但模型仍偶发把「15块以内」填进 `minPrice` 或误猜窗口号。因此 `SearchIntentNormalizer` 新增
   `normalize(SearchIntent raw, String queryText)`，由 `AiSearchIntentServiceImpl` 在解析后按原句正则确定性修正：
   明确区间（`X到Y`/`X-Y` 带单位）优先，其次后置上限（`X块/元以内|以下`）或前置上限（`不超过|最多...X`），「X元左右」清空硬价格边界；
   `windowId`/`categoryId` 仅在原句窗口/分类编号语境（如 `3号窗口`）出现对应数字时保留，否则置空。中文数字金额不强行覆盖模型结果。
3. **缓存处理**：意图缓存 24 小时 TTL 且 `promptVersion` 不参与命中判断，Prompt 升版后必须清理 Redis `search:intent:*`，
   否则会复用旧版抽错价格方向的缓存结果。
4. **运行形态**：本机 Windows 上以 Maven 打出的 fat jar 独立进程运行 `ai-service`（9116）与 `search-service`（9106）
   （原 IDEA 启动的旧类进程已替换），其余网关、商品、用户、认证服务仍由 IDEA 运行。Maven CLI 需指定 IDEA 使用的本地仓库
   `-Dmaven.repo.local="F:/UserData/.m2/repository"`，`-pl` 需带 `-am`；重打包前须先停止占用旧 jar 的进程，否则 Windows 下
   `spring-boot:repackage` 重命名 jar 失败。
5. **口味硬过滤建模细化与重建（2026-12-24）**：`ProductSearchDocument` 新增 `mandatoryTasteTags`，`product-service` 按规格组计算固定口味
   （某启用规格组全部选项识别且归一化为同一标签才算固定口味，无规格或含未识别选项不产生固定口味）；`MenuProductDocument` 与 ES 映射同步新增
   `mandatoryTasteTags`（keyword）；ES 与实时回查的排除过滤改用 `mandatoryTasteTags`，包含过滤仍用 `tasteTags`。`taste-filter-enabled` 默认改为
   `true`。重启 `product-service`（IDEA）与 `search-service`（新 fat jar）后调用 `POST /internal/search/rebuild` 返回 9 个窗口，索引重建 75 条并切换别名；
   ES 核验：`tasteTags` / `mandatoryTasteTags` 均为 keyword，28 条文档有可选口味、当前种子数据无固定口味（`mandatoryTasteTags` 全空）；
   包含 `SPICE:NONE` 命中 27 条，排除 `mandatoryTasteTags: SPICE:HOT` 命中 75 条（若按旧规则排除 `tasteTags: SPICE:HOT` 会误杀 27 条）。
   网关实测 `windowId=1`「15块以内不辣的鸡肉」`HYBRID`、`degraded=false`、0.37s，返回宫保鸡丁/鱼香肉丝（14 元、本窗口）；首个请求曾因向量路瞬态失败降级关键词，重试恢复。
