# 知识库适配作者数据集与失败提示可读化 计划

> 状态：待实施
> 提出日期：2026-12-22
> 关联文档：`docs/plans/ai/AI_RAG_KNOWLEDGE_PLAN.md`

## 1. 背景

2026-12-22 11:08 上传 `authors.tang.json`（《全唐诗》作者数据）索引失败，管理页只显示「知识文档解析或索引失败」。

已核实的证据：

| 来源 | 内容 |
|---|---|
| `logs/service/ai-service.log` | `知识文档索引失败，documentId=4，version=1，exceptionType=IllegalArgumentException` |
| 同一行线程名 | `[ai-knowledge-index-1]`，说明自动索引（`AiKnowledgeAsyncIndexer`）已生效，失败发生在异步重建里 |
| `ai_db.ai_knowledge_document` | id=4，`index_status=FAILED`，`retry_count=4`，`index_progress=0`，`chunk_count=0` |
| 文件实际结构 | 根数组 3675 个元素，字段为 `id` / `name` / `desc` |

失败链路：

1. 该文件没有 `paragraphs` 与 `title`，`isPoemDataset()` 判定为否，未走「一首一块」分支。
2. 落入通用 `flattenJson()`，数组内每个对象各成一节，共 3675 节。
3. `MAX_JSON_SECTIONS = 2000`，构建到第 2000 节时抛出「JSON 章节数量超过上限」。
4. 即使放宽该上限，普通文档的 `max-chunks-per-doc: 500` 也会在切块阶段拒绝 3675 块。

次生问题：`AiKnowledgeIndexServiceImpl.markFailed()` 把失败摘要写死为固定文案，解析器给出的可操作原因（如「请拆分后再上传」「切块数量超过上限」）只留在日志里，管理员无法自助判断。

## 2. 目标

- 作者类 JSON 不拆分文件、直接登记入库，一位作者一块。
- 解析器主动拒绝时，把可读原因写入台账 `last_error`，在管理页直接展示。
- 不改数据库结构、不改前端、不改现有诗词分支行为。

非目标：不做作者与诗作的关联检索，不做作者去重或合并，不支持 CSV/XML。

## 3. 方案

### 3.1 解析器新增作者数据集分支

文件：`ai-service/src/main/java/com/hbue/ordering/ai/support/AiKnowledgeDocumentParser.java`

**a) 新增判定 `isAuthorDataset(JsonNode root)`**

- 根节点是数组且非空。
- 首个对象元素同时含 `name` 与 `desc` 两个值节点（`isValueNode()`）。
- 不含 `paragraphs` 数组，与诗词分支互斥。
- 调用顺序：`parseJson()` 内先判 `isPoemDataset()`，再判 `isAuthorDataset()`，最后才走通用展开。顺序不可颠倒，诗词元素不满足 `desc` 条件，但作者元素必定无 `paragraphs`，靠顺序可以做零歧义的互斥。

**b) 新增 `parseAuthors(JsonNode root)`**

- 逐个元素读取 `name` 与 `desc`，`strip()` 后为空则跳过该条。
- 引用位置固定为 `作者 · <姓名>`，姓名为空时用「佚名」。
- 块文本为：

  ```
  姓名：<姓名>
  <desc 原文>
  ```

  两行都写进正文，是因为姓名既要在引用位置展示，也要参与向量语义；只放引用位置时，检索「李世民」虽能靠元数据命中，但块内若缺少姓名，模型回答时容易把作者生平归错人。
- `desc` 超过 `chunker.maxChars()`（当前 500）时按码点切窗，切点从窗口尾部向前回退到最近的 `。！？；` 之一，避免一句话被劈成两段；每块都重复「姓名：」行。
- 块数达到 `maxDatasetChunks`（当前 20000）时抛「作者数据集块数超过上限，请拆分后再上传」。
- 全部条目为空时抛「作者数据集未提取到有效内容，请确认字段为 name/desc」。

**c) 新增私有 `splitAuthorDesc(String desc)`**

不复用已有的 `splitPoemBody()`：后者按行累加，遇到单行本身超过上限时不做切分（`current.length() > 0` 才判断换块），而 `desc` 正是单行长文本，直接用会生成超大块。

**d) 类注释同步**

类头 javadoc 目前只写了「诗词数据集」一种结构化分支，需补充作者数据集，说明两类数据集都计入 `max-chunks-per-dataset`。

### 3.2 失败摘要保留可操作原因

文件：`ai-service/src/main/java/com/hbue/ordering/ai/service/impl/AiKnowledgeIndexServiceImpl.java`

`markFailed()` 改为调用新的 `failureSummary(Exception)`，规则：

| 异常类型 | 写入 `last_error` 的内容 | 理由 |
|---|---|---|
| `IllegalArgumentException` | 异常自身的 message | 解析器与切块器的拒绝原因均为本项目编写，只描述原件结构，不含地址与堆栈 |
| `BusinessException` | 异常自身的 message | 本类抛出的业务异常均为面向管理员的中文提示 |
| 其他（`IOException`、第三方客户端异常） | 固定「知识文档解析或索引失败，请稍后重试」 | 可能携带内网地址、文件路径或远端响应体 |

长度超过 480 字符时截断并追加「…」——`last_error` 列是 `VARCHAR(500)`。

实施时需先逐项核对 `BusinessException` 的抛出点（`requireStore`、`requireOriginalUnchanged`、`updateProgress` 冲突、`clearIndex` 内部），确认没有一处把第三方原始文案直接作为 message 透传；有的话对该处单独降级为固定文案。

### 3.3 单元测试

文件：`ai-service/src/test/java/com/hbue/ordering/ai/support/AiKnowledgeDocumentParserTest.java`

- `parsesAuthorDatasetByAuthor`：两条作者 → 2 块，`section` 为「作者 · 李白」，文本以「姓名：李白」开头。
- `splitsLongAuthorDescBySentence`：`desc` 超过 `maxChars` → 多块，每块都含姓名行，且切点落在句号后。
- `keepsQaJsonAsGeneric`：`[{question, answer}]` 仍走通用展开，路径为 `[0]`，防止作者分支误伤问答数据。
- `rejectsOversizedAuthorDataset`：构造超过上限的条目数 → 抛 `IllegalArgumentException`。

## 4. 不涉及的部分

- **数据库**：无需迁移。3675 块远低于 `max-chunks-per-dataset: 20000`，`chunk_total` 字段已存在。
- **配置**：无需新增配置项。
- **前端**：无需改动。`KnowledgeBaseView.vue` 已展示 `lastError`，本次改动只让它的内容变得可读。

## 5. 实施顺序

1. 解析器改动 + 单元测试。
2. 失败摘要改动 + 逐项核对 `BusinessException` 文案。
3. 在 IDEA 中编译 ai-service 后重启（项目约定禁止由 agent 运行 Maven）。
4. 手动对 `documentId=4` 点「重建」。

第 4 步不能省：该文档 `retry_count=4`，已超过 `max-retries: 3`，`selectPending` 的扫描条件是 `retry_count < 3`，定时对账不会再自动接手。

## 6. 验证清单

| 项 | 预期 |
|---|---|
| 上传后状态流转 | `PENDING → INDEXING → READY`，无需点重建 |
| 块数 | `chunk_count` 约 3675（个别作者生平超 500 字会多出几块） |
| 耗时 | CPU 上按 0.24s/块估算约 15 分钟，进度条应在 0→100 之间单调递增 |
| 检索 | 「李世民生平」能召回 `作者 · 李世民`；「初唐四杰」能召回对应作者 |
| 台账 SQL | `SELECT id, index_status, index_progress, chunk_count, chunk_total, last_error FROM ai_db.ai_knowledge_document WHERE id = 4;` |
| 失败提示 | 另外上传一个超过 2000 章节的问答 JSON，页面应显示「JSON 章节数量超过上限，请拆分后再上传」，而不是固定文案 |
| 回归 | `poet.tang.0.json` 重建后仍是 1000 块，诗词引用位置格式不变 |

## 7. 风险与回滚

- **误判风险**：恰好含 `name` + `desc` 的普通 JSON（如联系人数据）会走作者分支。因为块内容仍保留两个字段的完整值，不丢数据，检索可用性不受影响；若确需区分，后续按文件名或分类再细分。
- **体积**：3675 块 × 1024 维 float ≈ 15MB 向量，Milvus 无压力。
- **回滚**：删除 `isAuthorDataset`/`parseAuthors`/`splitAuthorDesc` 三处与 `failureSummary`，恢复固定文案即可，无数据副作用。

## 8. 待用户确认

1. `authors.tang.json` 当前有两条重复登记（id=3 已停用、id=4 失败），是否删除其中一条。
2. 作者数据是否继续挂在 `tang-poetry` 分类下，还是新增独立分类。

### 确认结果（2026-12-22）

- 第 2 项：新增独立分类 `tang-author`（展示名「唐诗作者」），已加入 `ai.knowledge.categories`
  与 `category-labels`。管理端下拉通过 `GET /ai/admin/knowledge/categories` 动态获取，
  无需改前端代码；已登记文档的分类不会自动变更，`documentId=4` 需在重建前改为 `tang-author`。
