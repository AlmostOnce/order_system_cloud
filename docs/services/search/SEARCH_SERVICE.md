# 菜品搜索服务

## 首期范围

`search-service`（端口 9106）以 Elasticsearch 9.x 保存可重建的当前可售菜品索引。商品服务仍是数据事实源：目录管理事务写入
`product_search_outbox`，发布器通过 RocketMQ `product-search-refresh-v1` 可靠重试；搜索服务按消息中的菜品 ID
读取单菜品最新快照并更新或删除文档。窗口、分类及食堂关联信息变化时刷新受影响窗口；旧版只有窗口 ID 的消息仍按窗口刷新。

索引每条文档对应一个菜品，含菜名、描述、价格、图片、分类、窗口、餐厅和位置。菜名、描述及层级名称使用 Elasticsearch 内置 `cjk`
analyzer；菜名采用 `search_as_you_type` 支持词前缀/联想匹配，不需要额外安装中文分词插件。

## 接口

| 方法 | 路径                                                                | 说明                                                                          |
|------|---------------------------------------------------------------------|-------------------------------------------------------------------------------|
| GET  | `/api/search/products?q=...&page=1&size=20`                         | 顾客搜索；支持可选 `naturalQuery` 与 `restaurantId`、`windowId`、`categoryId` 过滤；每页最多 100 条 |
| POST | `/internal/search/rebuild`                                          | 从商品主库全量重建；内部直连并提供 `X-Internal-Token`，不经网关               |
| GET  | `/internal/products/search/windows`                                 | 商品服务内部接口：可检索窗口 ID                                               |
| GET  | `/internal/products/search/windows/{windowId}/documents`            | 商品服务内部接口：窗口当前可售菜品快照                                        |
| GET  | `/internal/products/search/windows/{windowId}/products/{productId}` | 商品服务内部接口：单个可售菜品快照；不可售时返回空列表                        |

搜索接口要求 `CUSTOMER` JWT。关键词匹配菜名、菜品描述、分类、窗口名和餐厅名。


## 语义混合检索（S1-A 查询理解 / S1-B 向量召回 + RRF）

搜索服务在既有关键词检索之上叠加一条可选的语义链路：**查询理解（ai-service）→ ES 关键词候选 +
Milvus 向量候选（ai-service）→ RRF 融合（search-service）→ 商品实时回查 → 返回既有分页结构**。
当前 `search.hybrid.enabled`、`search.hybrid.intent-enabled` 与口味标签硬过滤 `taste-filter-enabled` 均默认开启（本地联调）；改环境变量为 `false` 即可退回对应能力。口味过滤规则：包含过滤使用全部可选口味 `tasteTags`，排除过滤只使用固定口味 `mandatoryTasteTags`（某个启用规格组全部选项命中同一标签时才算固定口味），索引已按新映射全量重建。

### 接口变化

| 项目 | 说明 |
|------|------|
| 请求参数 | `GET /api/search/products` 新增可选 `naturalQuery`（最长 80 字符）；`q` 由必填改为可选，两者至少一个非空 |
| 响应字段 | 新增 `searchMode`（`KEYWORD` / `INTENT` / `HYBRID` / `HYBRID_FALLBACK_KEYWORD` / `HYBRID_FALLBACK_VECTOR`）与 `degraded`（boolean），旧客户端可忽略 |
| 其它字段 | `keyword`、`page`、`size`、`total`、`items` 语义不变；意图/混合模式下 `total` 为候选键数量，受候选池上限约束 |

参数规则：`q` 与 `naturalQuery` 同时为空或全为空白时返回 400（`BusinessException`），不会落成 500。
只传 `q` 时完全走原有 ES 关键词路径；只传 `naturalQuery` 时关键词路以 `naturalQuery` 为主查询词；
两者同时存在时，关键词路以 `q` 为主（意图关键词作为 `should` 子句补充打分），向量路与查询理解以 `naturalQuery` 为输入。

### 开关与配置

| 配置 | 默认 | 说明 |
|------|------|------|
| `search.hybrid.enabled` | `true` | 向量召回与 RRF 融合总开关（设 `false` 可回滚） |
| `search.hybrid.intent-enabled` | `true` | 查询理解开关，可独立灰度（设 `false` 则不调用模型解析意图） |
| `search.hybrid.taste-filter-enabled` | `true` | 口味标签硬过滤：包含用 `tasteTags`，排除用 `mandatoryTasteTags`；开启前须已按新映射全量重建索引（含 `mandatoryTasteTags` 字段）并切换别名 |
| `search.hybrid.vector-top-k` | `20` | 向量候选数量，实际取值会被夹取到 AI 服务上限 |
| `search.hybrid.rrf-k` | `60` | RRF 平滑常数 |
| `search.hybrid.keyword-weight` / `vector-weight` | `1.0` / `1.0` | 两路权重，评测后再调 |
| `search.hybrid.keyword-pool-size` / `max-pool-size` | `50` / `200` | 关键词候选池与融合候选池硬上限 |
| `search.hybrid.intent-timeout-ms` / `vector-timeout-ms` | `20000` / `3000` | 两条远程调用的超时，与 Feign 读超时一致；本地 CPU 小模型首次未缓存推理实测可达 12–15 秒，热调用约 3–6 秒，缓存命中后整体搜索约 0.2–0.5 秒 |
| `search.intent.cache-ttl-hours` | `24` | 意图缓存时长；缓存存结构化意图、词表版本与追溯用 `promptVersion` |

对应环境变量见 `.env.example` 的 `SEARCH_*` 配置块。

意图缓存键为 `search:intent:{sha256(归一化查询)}`（NFKC、合并空白、去首尾空白、小写；NFKC 不做繁简转换）。
缓存命中只校验 `TasteTagVocabulary.VERSION`：`promptVersion` 仅记录当时生成所用的 Prompt 版本，**不会**因 Prompt 升版自动失效。
因此修改 Prompt 后如需立即生效，必须删除 Redis `search:intent:*` 或等待 TTL 到期。

### 降级矩阵

| 故障点 | 处理 | 返回 |
|--------|------|------|
| 查询理解超时/失败/输出不可解析 | 使用空意图继续检索 | 纯意图模式 `searchMode=KEYWORD`；混合模式 `HYBRID`；均 `degraded=true` |
| 意图缓存不可用 | 跳过缓存，正常调用模型 | 正常结果 |
| 抽取的窗口/分类编号不存在，或存在性校验 ES 异常 | 丢弃该抽取范围条件（用户显式传入的范围不受影响） | 按当前检索模式返回 |
| 向量召回超时/失败 | 跳过向量路，只用关键词候选 | `searchMode=HYBRID_FALLBACK_KEYWORD`、`degraded=true` |
| ES 关键词候选召回失败，但向量路成功（仅混合模式） | 跳过关键词路，只用向量候选 | `searchMode=HYBRID_FALLBACK_VECTOR`、`degraded=true` |
| 关键词与向量两路同时失败（仅混合模式） | 整个请求失败，不伪装成「无菜可搜」 | 503 业务错误（`CommonErrorCode.SERVICE_UNAVAILABLE`） |
| 纯意图模式（未开混合）下 ES 候选召回失败 | 无向量路可回退，整个请求失败 | 异常向上抛出 |
| 翻页超出候选池 | 返回当前页空列表，保持原 `total`（候选键数）与 `searchMode` 口径 | 与正常页同一模式，不再回退普通 ES 分页 |
| 商品实时回查失败 | 整个请求失败 | 现有业务错误码，不返回过期快照 |

商品价格、可售状态与所属范围一律以商品服务当前数据为准：意图/混合模式只对当前页候选逐条回查，
已下架或不再满足范围、价格及（开关开启时的）口味条件的候选被丢弃，因此该页条数可能少于 `size`。

### 索引字段依赖与口味词表限制

口味标签硬过滤依赖 ES 索引里的 `tasteTags` 字段（Keyword 类型）。该字段由商品服务在生成可售快照时
按共享受控词表归一化写入，索引需要按新映射重建（`POST /internal/search/rebuild`）后才存在。

**当前必须保持 `taste-filter-enabled=false`**，原因有二：

1. 索引尚未按含 `tasteTags` 的新映射重建前，字段缺失会使硬过滤不生效或结果异常；
2. 更重要的语义缺陷：当前快照把菜品**所有启用规格组的全部选项标签取并集**写入 `tasteTags`。例如一道菜
   既有「不辣」又有「特辣」选项时，会同时带 `SPICE:NONE` 与 `SPICE:HOT`，若用户搜「不辣」并排除 `SPICE:HOT`，
   这道菜会被误杀。在标签改为按选项/默认规格语义建模前，不宜开启硬过滤。

即使后续打开开关，实时回查（`ProductHybridSearchServiceImpl`）也会执行与 ES（`ProductSearchServiceImpl`）
完全一致的包含与排除规则，不会出现向量候选绕过过滤的情况。

### 学生端接入现状

学生端 `order_system_cloud_user`（仅 CUSTOMER 端）已完成静态代码接入：

- `api/search.uts` 的 `searchProducts` 新增可选 `naturalQuery` 与 `windowId` 参数，并解析 `searchMode`、`degraded`。
- `pages/search/search.uvue` 提交搜索时把当前提交关键词同时作为 `q` 与 `naturalQuery` 传入；
  分页 `hasMore` 按「本页返回非空且累计条数 < total」判断，兼容混合检索单页少于 `size` 或越界空页的情况，未新增解释性 UI 文案。
- `pages/menu/menu.uvue` 的「本店搜索」由本地菜单过滤改为调用同一搜索接口并传当前 `windowId`，支持自然语言、价格/口味与分页加载；
  输入防抖 300ms、不传 `queryId`（不写入搜索意图采集），点击结果仍定位到菜单对应菜品；后端接口契约未变，仅复用既有 `windowId` 过滤参数。

该接入尚未经过 HBuilderX/uni-app 编译与真机联调验证；服务端 `search.hybrid.enabled` 与 `search.hybrid.intent-enabled`
运行时默认已开启（`taste-filter-enabled` 仍默认关闭），学生端一旦传入 `naturalQuery` 即会进入查询理解与混合检索链路。

### 关联接口

| 服务 | 接口 | 说明 |
|------|------|------|
| ai-service | `POST /ai/search/understand` | 查询理解，场景编码 `search_intent`，仅 `CUSTOMER` 可调用；返回新增 `promptVersion` |
| ai-service | `POST /ai/vectors/menu/search` | 复用既有菜单向量检索，只读候选定位与相似度 |

查询理解场景与 Prompt v1 由 `docs/database/migrations/ai_db/V15__seed_search_intent_scene.sql` 初始化；
`docs/database/migrations/ai_db/V16__update_search_intent_prompt_v2.sql` 新增并激活 Prompt v2（v1 归档），修正点：

1. 「不辣」映射为 `tasteTags` 中的 `SPICE:NONE`，禁止写入 `excludeTasteTags`（`excludeTasteTags` 只放明确排斥的口味编码）；
2. 口味词同时保留在 `keywords` 中，保证 `taste-filter-enabled=false` 时口味诉求仍参与关键词/向量检索；
3. 金额只填数字（区间字符串不作为约定格式）；`windowId`/`categoryId` 仅在用户明确给出数字编号时填写，
   档口名与分类名只放进 `keywords`，禁止猜测编号。

V16 已在 `ai_db` 将 Prompt 升到 v2；随后本机真实模型测试发现 `qwen2.5:1.5b` 对负面禁令（如「严禁把不辣写成排除 SPICE:NONE」）
存在反向诱导（仍把 `SPICE:NONE` 填进 `excludeTasteTags`），故新增并已执行 `V17__update_search_intent_prompt_v3.sql`：

1. V17 将 Prompt 升到 **v3（当前 ACTIVE，v1/v2 均 ARCHIVED）**：删除负面排雷句式，改为 5 组正面输入/JSON 少样本示例，
   明确 `SPICE:NONE` 归 `tasteTags`、`excludeTasteTags` 只放「不要蒜香」类具体风味排斥。实测口味编码抽取准确率显著提升。
2. 针对 1.5B 小模型仍偶发把「X块以内」数字填到 `minPrice`、或在「2号窗口」语境输出其他编号的问题，
   在 `SearchIntentNormalizer.normalize(SearchIntent, String queryText)` 中新增**按用户原句的确定性校正**
   （区间端点匹配 > 上限表达匹配 > 「X元左右」清空硬边界；窗口/分类编号必须出现在原句对应编号语境中，否则丢弃），
   由 `AiSearchIntentServiceImpl.parseIntent` 调用。校正不增加模型调用耗时。
3. 中文注释/正文 HEX 前缀均已用 `HEX(LEFT(content,3))` 核验为正常 UTF-8（`E4BD...` 开头，无双重编码乱码）。
4. 注意：Prompt 升版不会自动击穿 Redis `search:intent:*` 意图缓存；本机切换 Prompt 后已手动清理该前缀缓存。
5. 查询理解系统提示在运行时还会追加 `AiInputGuard.systemPrompt` 安全后缀与受控口味词表。

## 初始化和运行配置

1. **已完成（2026-10-28）**：在 `product_db` 执行 V9 创建 outbox，并执行 V10 增加可空 `product_id`。V10 执行前的备份为
   `C:\Users\DELL\.codex\backups\order_system_cloud\product_db_before_search_incremental_20261028_153245.sql`，SHA-256 为
   `e393c468dbfa83a0310276972f39bbf584cd1d65c0a753635b5550b8355ed935`；迁移前后 outbox 均为 0 条。
2. 使用 Docker Compose `search` profile 启动 Elasticsearch；默认地址为 `http://127.0.0.1:9200`。
3. RocketMQ `mq` profile 的初始化器会创建 `product-search-refresh-v1` Topic。
4. product-service 与 search-service 默认包含 `search-mq` profile；两端 `ROCKETMQ_NAMESERVER`、`INTERNAL_SCOPE_TOKEN`
   必须一致。升级时先停止所有旧版搜索消费者，再部署能识别新旧消息的搜索消费者，最后部署商品生产者；旧消费者仍写旧物理索引，不能与新版本混跑。运行中的
   MQ 主题是否已创建仍需核实。
5. 搜索服务为已有 `menu-products-v1` 建立 `menu-products-current`
   别名；空索引首次初始化时后台重建，失败后重试。后续启动已有数据时不执行全量同步。增量事件和窗口刷新使用共享读锁及窗口锁；全量重建使用写锁，在独立物理索引写入并核对文档数量后原子切换别名，旧索引保留。消息处理失败由
   MQ 重试；默认每天 03:30 对比商品快照和索引，修复缺失、过期或多余的文档。
6. 将 `docs/nacos/gateway-service.yaml` 中 search-service 路由发布到 Nacos 后，经网关访问 `/api/search/**`。

2026-10-28 已从商品服务快照向旧物理索引写入 75 道可售菜品，并以相同查询条件确认“鸡肉”命中 8
道菜。增量同步、别名切换及对账是本次新源码，尚未构建或运行验收；当前运行的旧服务尚未使用这些改动。同步是异步最终一致；直接改
MySQL 不产生事件，由定期对账补偿。同步使用窗口锁内读取最新快照处理重复和乱序消息，当前尚未实现独立的持久化版本号或栅栏令牌，不能声称
Redis 锁丢失后的旧写入有版本隔离。旧索引与失败影子索引不会自动清理，需人工确认后管理。

### 2026-11-06 搜索Outbox与MQ路由核对

product_search_outbox为0条，但Elasticsearch的menu-products-current别名指向menu-products-v1，当前有75个文档。此表只在商品管理业务事务发生菜品/窗口变更时登记，不是搜索文档存储；发布成功保留记录，03:
20清理超过30天的已发布记录，不能把空表当作搜索索引不存在。直接执行SQL修改商品不会触发业务Outbox。

实际检查发现product-search-refresh-v1主题缺失，已补建4读4写队列并核验NameServer路由。未伪造Outbox或修改菜品来验证；本次未运行Maven、构建或重启服务，真实商品变更到搜索消费端的端到端验证尚未进行。
