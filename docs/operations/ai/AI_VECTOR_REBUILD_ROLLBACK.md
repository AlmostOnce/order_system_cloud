# 菜单向量集合换模型重建与回滚 Runbook（P1-10）

> 对应缺口：`P1-10 向量集合隔离与重建方案`。
> 适用范围：`ai_menu_vectors_v2`（菜单公共域集合）在更换 embedding 模型 / 维度 / schema 时的隔离重建、校验、切流与回滚。知识库集合 `ai_knowledge_vectors_v1` 与后续工单/用户记忆集合遵循同一套「集合名带版本号、新集合全量重建、校验后切流、观察期后下线旧集合」原则，但各自独立执行，不在同一集合内混写。
> **状态说明**：本文是运维方案与脚本化流程说明。2026-12-18 ~ 12-21 已按该原则实际完成一次换模型重建（社区转包 `batiai/qwen3-embedding:0.6b` → 官方 `qwen3-embedding:0.6b`，`v1` → `v2`，75 条全量重算并检索校验通过），但「一键脚本」尚未纳入发布流水线，也尚未做带双集合并存 + 回滚的自动化演练；文中命令为可执行参考，执行前需按当次环境替换占位符。

## 1. 为什么必须新建集合而不是原地改

- embedding 模型一旦更换，向量空间即不可比：2026-12-18 实测两个 `qwen3-embedding:0.6b` 转包/官方包同为 1024 维，但同一批中文样本余弦值不同（「鸡腿饭↔宫保鸡丁」0.5908 vs 0.6036），**同集合混用两套向量会召回错乱**。
- Milvus 集合的 `embedding-dimension` 创建后不可直接修改；`spring.ai.vectorstore.milvus.embedding-dimension` 与 `spring.ai.ollama.embedding.model` 必须和集合内已有向量一致。
- 因此约定：**集合名带版本号**（`ai_menu_vectors_v{N}`），换模型/维度/schema 时递增版本号新建集合，全量重算并校验后再切流；禁止手工直接改在线集合，禁止只改 `AI_OLLAMA_EMBEDDING_MODEL` 指向旧集合。

## 2. 关键配置与数据契约（切流前后的唯一事实来源）

| 项 | 位置 | 当前值 / 说明 |
|---|---|---|
| 菜单集合名 | `spring.ai.vectorstore.milvus.collection-name`（`MILVUS_COLLECTION`） | `ai_menu_vectors_v2`；集合名仅允许字母/数字/下划线 |
| 集合 schema | `spring.ai.vectorstore.milvus.embedding-dimension` / `index-type` / `metric-type` | `1024` 维、`HNSW`、`COSINE`（`M=16`、`efConstruction=200`）；由 `initialize-schema=true` 首次自动建集合，生产应改 `false` 由初始化流程统一建 |
| 本地 embedding 模型 | `spring.ai.ollama.embedding.model`（`AI_OLLAMA_EMBEDDING_MODEL`） | `qwen3-embedding:0.6b`，固定本地 Ollama，不随聊天模型切换 |
| 集合配置解析 | `AiModelCatalogImpl` | 读 `collection-name`、`embedding.model`、`embedding-dimension` 写入每份文档 metadata 与登记表 |
| 文档账本 | `ai_db.ai_vector_document` | 记录 `collection_name`、`source_type`、`doc_id`、`content_hash`、`embedding_model`、`embedding_dimension`、`schema_version`、`window_id`；**按集合名隔离账本**，切流时新集合账本从空开始，由全量同步重建 |
| 结构版本 | `AiVectorMenuServiceImpl.SCHEMA_VERSION` | `v2`（metadata 含 `snapshotAt`）；文本拼接规则或 metadata 结构变化时递增 |
| 文档主键 | `menu:{productId}` | 主键列 `VarChar(36)`，超长直接失败而非截断，避免主键碰撞 |
| 差量判据 | `AiVectorMenuServiceImpl.isUpToDate` | `schemaVersion` + `embeddingDimension` + `embeddingModel` + `contentHash` 四项全一致才跳过；任一变化触发重建 |
| 同步租约 | `scheduler:lock:ai-vector-menu-sync` | 全量默认 600s、增量 20s；并发手工触发返回 409 `COMMON_409`，定时任务遇锁跳过 |
| 触发接口 | `POST /api/ai/vectors/menu/sync?force=true` | `SYSTEM_ADMIN` / `GENERAL_MANAGER`，`@Audited(action="AI_VECTOR_MENU_SYNC")`；`force=true` 忽略四项判据强制全量重建 |
| 检索接口 | `POST /api/ai/vectors/menu/search` | 任意已认证角色；过滤恒带 `sourceType == "menu_product"`，命中含 `sourceType` 与 `snapshotAt` |
| 链路诊断 | `POST /api/ai/vectors/test/ingest` → `/test/search` → `/test/cleanup` | 独立于商品快照，用 `test_ingest` 来源验证 Ollama embedding + Milvus 连通性 |

> 注意：`.env.example` 中 `MILVUS_COLLECTION` 与 `AI_OLLAMA_EMBEDDING_MODEL` 仍为历史值 `ai_menu_vectors_v1` / `batiai/qwen3-embedding:0.6b`；实际生效值以 `application.yml` 默认值与本机 `.env` 为准。执行换模型时务必同步更新部署环境的这两个变量，避免回退到旧集合。

## 3. 重建三步流程（`<collection>_rebuild` + 校验 + 切流）

约定本次把集合从 `ai_menu_vectors_v2` 升到 `ai_menu_vectors_v3`，embedding 模型从 `M_old` 换到 `M_new`（维度 `D_new`）。期间两套集合与两套账本并存，旧集合 `v2` 保持可服务，**不在 v2 上混写新模型向量**。

### 步骤 0：前置检查与准备

1. 确认新模型已拉取且维度已知：

   ```bash
   ollama pull <M_new>
   curl -s http://127.0.0.1:11434/api/embed -d '{"model":"<M_new>","input":"宫保鸡丁"}' | python -c "import sys,json; print(len(json.load(sys.stdin)['embeddings'][0]))"
   ```

   输出维度必须等于 `D_new`，并据此同步修改 `application.yml` 的 `embedding-dimension`（若维度变化）。
2. 记录当前基线，供校验与回滚对照：
   - 当前集合文档数：`ai_vector_document` 中 `collection_name='ai_menu_vectors_v2'` 的行数；
   - 当前检索效果：用 §4 的固定查询集记录首位命中与 COSINE 分数；
   - 当前配置：`MILVUS_COLLECTION`、`AI_OLLAMA_EMBEDDING_MODEL`、`schema_version`。
3. 选低峰窗口；确认 `product-service` 与 `ai-service` 健康，Redis 租约键 `scheduler:lock:ai-vector-menu-sync` 无滞留（正常同步结束即释放）。

### 步骤 1：`<collection>_rebuild`（新集合全量重建）

推荐用独立部署实例/进程做重建，避免切流前影响线上 `v2` 的读流量：

1. 以新集合与新模型配置启动重建实例（不注册到网关流量，或与线上隔离）：

   ```bash
   export MILVUS_COLLECTION=ai_menu_vectors_v3
   export AI_OLLAMA_EMBEDDING_MODEL=<M_new>
   # 若维度变化，需同步改 application.yml 的 spring.ai.vectorstore.milvus.embedding-dimension=D_new
   export AI_VECTOR_MENU_BOOTSTRAP_ENABLED=false   # 先关闭启动自动同步，改由受控触发
   java -jar ai-service/target/ai-service-*.jar --spring.profiles.active=...
   ```

   首次写入时 Spring AI（`initialize-schema=true`）按 `D_new` / `HNSW` / `COSINE` 自动创建 `ai_menu_vectors_v3`；生产环境应预先用管理脚本建好集合并设 `initialize-schema=false`。
2. 先做链路诊断（验证新 embedding + Milvus 连通）：

   ```bash
   curl -X POST http://127.0.0.1:9116/api/ai/vectors/test/ingest \
     -H "Authorization: Bearer <ADMIN_TOKEN>" -H "Content-Type: application/json" \
     -d '{"title":"链路测试","content":"宫保鸡丁，鸡肉与花生，微辣"}'
   curl -X POST http://127.0.0.1:9116/api/ai/vectors/test/search \
     -H "Authorization: Bearer <ADMIN_TOKEN>" -H "Content-Type: application/json" \
     -d '{"query":"宫保鸡丁","topK":3}'
   curl -X POST http://127.0.0.1:9116/api/ai/vectors/test/cleanup \
     -H "Authorization: Bearer <ADMIN_TOKEN>"
   ```
3. 触发新集合全量重建（走 `AiVectorMenuServiceImpl` 的差量 + 强制重建，保证账本、metadata、删除顺序全部与线上一致）：

   ```bash
   curl -X POST "http://127.0.0.1:9116/api/ai/vectors/menu/sync?force=true" \
     -H "Authorization: Bearer <ADMIN_TOKEN>"
   ```

   响应应返回 `collectionName=ai_menu_vectors_v3`、`embeddingModel=<M_new>`、`embeddingDimension=D_new`、`force=true`、`indexedDocuments == totalDocuments`、`removedDocuments == 0`。写入按 `ai.vector.menu.batch-size`（默认 16）分批，每批「先删旧登记 → 删旧向量 → embedding 写入 → 写回登记」，任一步失败由下一轮幂等补齐，不依赖大事务。

### 步骤 2：校验（不通过不切流）

逐项核对，全部通过才进入切流：

| 校验项 | 方法 | 通过标准 |
|---|---|---|
| 集合 schema | Milvus `describe collection` / `ATTACH` 等价命令 | `FloatVector dim=D_new`、`HNSW`、`COSINE`；`M=16`、`efConstruction=200` |
| 账本数量一致 | `SELECT COUNT(*) FROM ai_vector_document WHERE collection_name='ai_menu_vectors_v3' AND source_type='menu_product'` | 等于 `product-service` 可检索菜品快照数，且与 `sync` 响应 `totalDocuments` 一致 |
| 账本字段一致 | 抽查/聚合 `embedding_model`、`embedding_dimension`、`schema_version` | 分别为 `<M_new>`、`D_new`、`v2`，无 `NULL`、无旧模型残留 |
| metadata 一致 | 检索命中回看 `embeddingModel` / `embeddingDimension` / `schemaVersion` / `snapshotAt` | 与配置一致，`snapshotAt` 为 ISO-8601 UTC 非空 |
| 检索效果 | 用 §4 固定查询集调 `POST /api/ai/vectors/menu/search` | 首位命中与分数符合预期，无空结果/错乱召回，`sourceType=menu_product` |
| 来源隔离 | 搜索结果中不应混入 `test_ingest` 或其它域数据 | 全部 `sourceType=menu_product`，窗口/餐厅/分类过滤生效 |
| 指标健康 | `GET /actuator/metrics/ai.vector.sync.calls`、`ai.vector.search.calls` | `result=success` 增长，无 `failure` 突增；新鲜度 Gauge 已推进 |

### 步骤 3：切流与回滚

**切流**：把线上 `ai-service` 实例的 `MILVUS_COLLECTION` 与 `AI_OLLAMA_EMBEDDING_MODEL`（及维度配置）改为 `v3` / `<M_new>`，重启并完成 Nacos 注册；随后经网关做一次只读检索冒烟 (`POST /api/ai/vectors/menu/search`)。切流后保留 `v2` 集合与账本至少一个观察周期（建议覆盖一次每日 `04:10` 定时对账）。

**回滚**（切流后发现问题，例如检索退化、模型不可用、账本异常）：

1. 将线上配置改回 `ai_menu_vectors_v2` / `<M_old>`（及旧维度），重启 `ai-service`。
2. 因观察期内 `v2` 集合与账本未被新模型写入，可立即恢复服务；若期间商品发生变更，执行一次差量同步 `POST /api/ai/vectors/menu/sync`（`force=false`）补齐。
3. 记录回滚原因与 `v3` 的检索对比数据，修复后再重新走 §3 全流程。**禁止把 `AI_OLLAMA_EMBEDDING_MODEL=<M_new>` 与 `MILVUS_COLLECTION=ai_menu_vectors_v2` 组合部署**——那会让新模型向量写入旧空间。

**观察期后下线旧集合**（确认 `v3` 稳定）：

1. 删除旧集合 `ai_menu_vectors_v2`（Milvus `drop collection`），或先备份卷/快照再删。
2. 清理旧集合账本行：

   ```sql
   USE ai_db;
   SELECT COUNT(*) FROM ai_vector_document WHERE collection_name = 'ai_menu_vectors_v2';
   DELETE FROM ai_vector_document WHERE collection_name = 'ai_menu_vectors_v2';
   ```

   > 账本删除是低风险清理（仅删旧集合行，不影响 `v3`）；执行前仍建议先 `SELECT` 核对 `collection_name`，避免误删当前在线集合。

## 4. 固定检索校验集（回归对照）

切流前后用同一组查询比对首位命中与 COSINE 分数，用于发现向量空间错乱或明显退化（示例查询，按实际菜品补充到 10–20 条）：

| 查询词 | 关注点 |
|---|---|
| `宫保鸡丁` | 精确菜名应命中自身且分数居首 |
| `麻辣牛肉面` | 语义相近的面食应出现在前列 |
| `有鸡腿的饭` | 描述型长查询应命中含鸡腿的饭类 |
| `清淡不辣的菜` | 口味/描述语义召回，且窗口过滤生效 |
| `windowId=3` 加上述任一查询 | 过滤表达式与 `sourceType == "menu_product"` 生效 |

## 5. 职责边界与未覆盖项

- **唯一写入方**：`ai-service` 统一负责菜单向量写入与重建，其它服务不得写同一集合（ADR-0001 §6）。
- **隔离域**：菜单公共域、知识文档域（`ai_knowledge_vectors_v1`）、未来工单与用户长期记忆各用独立集合；用户记忆检索必须带 `user_id` 过滤，不得靠过滤条件在同一集合内模拟隔离。
- **派生数据**：向量只是语义召回候选，价格、库存、上下架等事实一律回查 `product-service`；`snapshotAt` 是快照新鲜度提示，不是商品当前状态。
- **未脚本化 / 未演练**：目前尚无 `<collection>_rebuild` 一键脚本与 CI 发布门禁，双集合并存 + 回滚的自动化演练也未执行；知识库/工单/用户记忆集合的重建流程仅沿用本原则，未单独建 runbook。下一步可把 §3 固化为脚本并纳入发布流程。
