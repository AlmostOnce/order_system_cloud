# 菜单向量同步：MQ 事件驱动增量 + 定时全量对账兜底

更新时间：2026-12-21
状态：第 1～4 步代码与文档已完成（迁移已执行并核验；增量方法与事件消费端已落地；README 已更新）。按项目约束未运行 Maven，编译与单测需在有权限的环境中执行后确认
范围：仅 `ai-service` 与 `ai_db`；`product-service` 事件生产侧不改，`search-service` / `recommendation-service` 现有消费端不改
关联：[ai-service README](../../../ai-service/README.md)、迁移脚本目录 `docs/database/migrations/ai_db/`、事件生产端 `product-service/.../messaging/ProductSearchOutboxPublisher.java`

## 1. 问题

`ai-service` 的菜单向量库目前只有两个触发点（`ai-service/.../task/AiVectorMenuSyncTask.java:87-88`、`:121`）：

| 触发点 | 频率 | 行为 |
| --- | --- | --- |
| 启动补偿 `bootstrapSynchronize` | 服务启动后一次，失败按 60s 重试直到成功 | 全量差量同步 |
| 定时对账 `reconcile` | `0 10 4 * * *`，每天 04:10 | 全量差量同步 |
| 手动接口 `POST /ai/vectors/menu/sync` | 人工触发 | 全量差量同步，`force=true` 时强制重建 |

后果：菜品新增、改名、下架后，最长要等 **24 小时**才反映到语义检索结果里。

检索侧会回查商品服务的实时价格与可售状态（`AiVectorMenuServiceImpl` 类注释与 `/ai/vectors/menu/search` 契约），所以不会因此下错单；真正受影响的是**召回质量**——新菜搜不到，已改名/下架的菜仍以旧文本被召回。

## 2. 已核实的现状

### 2.1 同步链路的真实结构

| 事实 | 证据 |
| --- | --- |
| 同步是全量差量：先读全部可检索窗口快照，再与登记表按 `docId` 比对，只对变更项 embedding | `AiVectorMenuServiceImpl.java:575-636`（`executeSync`） |
| 商品快照靠逐窗口 Feign 拉取，N 个窗口 N 次调用 | `AiVectorMenuServiceImpl.java:660-682`（`loadSourceDocuments`） |
| 差量判据是四项同时一致：`schemaVersion` + `embeddingDimension` + `embeddingModel` + `contentHash` | `AiVectorMenuServiceImpl.java:869-879`（`isUpToDate`） |
| 写入顺序固定为「先让登记失效 → 删旧向量 → 写新向量 → 写回登记」，规避 Milvus 不支持 upsert | `AiVectorMenuServiceImpl.java:929-953`（`indexDocuments`） |
| 删除顺序固定为「先删向量 → 再删登记」，避免残留孤儿向量 | `AiVectorMenuServiceImpl.java:893-908`（`removeStaleDocuments`） |
| 互斥用 Redis 固定租约 `ai-vector-menu-sync`，默认 600s，不续期 | `AiProperties.java:513-520`、`application.yml:345-346`、`common-redis` 的 `ScheduledTaskLock.tryAcquire` |
| 登记表 `ai_vector_document` **没有窗口维度** | `docs/database/migrations/ai_db/V2__create_ai_vector_document_table.sql:20-44` |

### 2.2 事件生产侧已经具备

| 事实 | 证据 |
| --- | --- |
| 商品目录变更在业务事务内写 Outbox，再由定时器发布到 RocketMQ | `product-service/.../messaging/ProductSearchOutboxWriter.java`、`ProductSearchOutboxPublisher.java:27-40` |
| 事件载荷只有触发信号，不复制商品主数据：`(version, eventId, windowId, productId)` | `product-service/.../messaging/ProductSearchRefreshEvent.java` |
| `productId == null` 表示窗口级变更（窗口资料、窗口启停、分类增删改、餐厅换挂），否则表示单菜品变更 | `ProductAdministrationServiceImpl.java:328/353/404/443/467`（窗口级）、`:530/579/603`（菜品级）、`RestaurantAdministrationServiceImpl.java:206/267`、`ProductSpecificationServiceImpl.java:147` |
| 目的地 `product-search-refresh-v1` 已有两个独立消费组：ES 索引 `product-search-index-v1`、推荐 `recommendation-product-refresh-v1` | `search-service/src/main/resources/application-search-mq.yml:7-11`、`recommendation-service/src/main/resources/application-recommendation-mq.yml:23-25` |

### 2.3 可复用的读接口

`product-api` 的 `ProductSearchSourceClient` 已提供三个内部接口，其中单菜品接口在菜品不可售时返回**空列表**（见 `docs/services/search/SEARCH_SERVICE.md:20`）：

- `GET /internal/products/search/windows`
- `GET /internal/products/search/windows/{windowId}/documents`
- `GET /internal/products/search/windows/{windowId}/products/{productId}`

### 2.4 ai-service 侧的基础设施已就绪

| 事实 | 证据 |
| --- | --- |
| 已引入 `spring-cloud-starter-stream-rocketmq` | `ai-service/pom.xml:119` |
| 已通过 `spring.config.import: classpath:audit-mq.yml` 接入 RocketMQ binder（生产者侧） | `ai-service/src/main/resources/application.yml:9-13` |
| 现有实现刻意把 `vectorStore` 排除出函数目录，避免 Spring Cloud Function 自动注册出一个没有目的地的消费端 | `ai-service/src/main/resources/application.yml:56-64` |

## 3. 目标与非目标

目标：

1. 商品目录变更后，向量库在**秒级**内反映新文本；下架/停用后对应向量被删除。
2. 复用现有 Outbox 与 MQ 链路，不新建消息系统、不改事件契约、不影响现有两个消费者。
3. 保留每日全量对账与启动初始化，作为事件丢失、结构升级、历史数据不一致的兜底。
4. 本地没有 RocketMQ 时可用一个开关关掉消费端，服务照常启动。

非目标：

- 不改 `product-service` 的事件结构、发布频率与 Outbox 表。
- 不引入 CDC / binlog 订阅。
- 不做「检索时实时 embedding」。
- 不改动检索接口的返回契约（`sourceType` / `snapshotAt` 语义不变）。

## 4. 方案总览

```
商品变更事务
  └─ product_search_outbox（同事务）
       └─ ProductSearchOutboxPublisher → RocketMQ: product-search-refresh-v1
            ├─ search-service        (group: product-search-index-v1)      → ES 索引
            ├─ recommendation-service(group: recommendation-product-refresh-v1) → 推荐弱信号
            └─ ai-service            (group: ai-vector-menu-v1)           → 本次新增
                 └─ ProductVectorRefreshConsumer
                      ├─ productId == null → syncMenuWindowIfIdle(windowId)     窗口级差量
                      └─ productId != null → syncMenuProductIfIdle(windowId, productId) 单菜品差量
                           └─ 复用 executeSync 的差量核心（prepare / isUpToDate / indexDocuments / removeStale）

每日 04:10 reconcile + 启动补偿：保持全量差量，作为兜底
```

事件只是**触发信号**：消费端不回放事件里的数据，一律回查商品服务最新快照再与登记表比对。因此旧事件不会覆盖新数据——它读到的永远是最新库内状态，天然避免乱序问题，重复消费也天然幂等。

## 5. 数据层变更

### 5.1 新增迁移

新增 `docs/database/migrations/ai_db/V9__add_window_id_to_ai_vector_document.sql`：

```sql
-- 第一条可执行语句固定为 SET NAMES utf8mb4，避免中文注释被客户端按 latin1 二次编码
SET NAMES utf8mb4;

USE ai_db;

-- MySQL 8 不支持 ADD COLUMN IF NOT EXISTS，用 information_schema 判断后动态执行，保证可重复执行
-- 列允许为 NULL：历史行回填依赖 product-service 数据，迁移脚本不跨库取数
-- 索引用于「按窗口查出该窗口已登记的全部 docId」，是窗口级删除的定位依据
```

要点：

- `window_id BIGINT UNSIGNED NULL`，注释说明用途
- 新增索引 `idx_ai_vector_document_window (collection_name, source_type, window_id)`
- 幂等：先查 `information_schema.columns` / `information_schema.statistics`，不存在才 `ALTER`
- 执行迁移需带 `--default-character-set=utf8mb4`；核验中文注释用 `HEX(column_comment)` 判断是否以 `E4`–`E9` 开头，不能用终端肉眼判断

### 5.2 历史数据回填

迁移后历史行 `window_id` 为 `NULL`。回填不需要单独的数据修复脚本：部署后执行一次 `POST /ai/vectors/menu/sync?force=true`，`executeSync` 会对全部 desired 行执行 `upsert`，补齐 `window_id`。

在回填完成前，窗口级删除只对新行生效，旧行由每日全量对账收敛。这是**有意的过渡状态**，不额外写补偿脚本。

### 5.3 代码侧改动

| 文件 | 改动 |
| --- | --- |
| `ai-service/.../model/AiVectorDocumentDO.java` | 新增 `windowId` 字段（中文注释说明它是窗口级删除的定位依据，非业务事实） |
| `ai-service/.../mapper/AiVectorDocumentMapper.java` | `selectByCollection`、`selectByCollectionAndSourceType` 字段列表补 `window_id`；`upsert` 插入列与 `ON DUPLICATE KEY UPDATE` 补 `window_id`；新增 `selectByWindow(collectionName, sourceType, windowId)` |
| `AiVectorMenuServiceImpl.prepareDocuments` | 登记行写入 `source.windowId()` |

`selectByWindow` 必须是参数绑定查询（`#{...}`），不得拼接 `windowId` 或来源类型。

## 6. 领域层改造

### 6.1 接口新增

`AiVectorMenuService` 增加两个方法，都允许返回空 `Optional`（表示未拿到租约）：

```java
Optional<AiVectorSyncResponse> syncMenuWindowIfIdle(Long windowId);
Optional<AiVectorSyncResponse> syncMenuProductIfIdle(Long windowId, Long productId);
```

### 6.2 差量核心抽取

把 `executeSync` 第 3～6 步（读登记 → 清理消失文档 → 判断待重建 → 分批写入）抽成以「文档范围」为参数的私有方法：

- 入参：`desired`（本次目标文档集合）、`registered`（同范围现有登记）
- 出参：`indexed / skipped / removed` 三元组
- 三个入口共用同一实现：
  - 全量：`desired` 来自全部窗口快照，`registered = selectByCollection`
  - 窗口：`desired` 来自 `loadWindowDocuments(windowId)`，`registered = selectByWindow(...)`
  - 菜品：`desired` 来自 `loadProductDocument(windowId, productId)`，`registered` 为该 `docId` 的单行

抽取后必须保持原有两条顺序约束不变：**重建时先让登记失效再删旧向量**，**删除时先删向量再删登记**。

### 6.3 窗口级刷新语义

`syncMenuWindow(windowId)`：

1. 拉取该窗口快照（窗口停用时内部接口返回空列表）
2. `desired` 由快照构造，`registered = selectByWindow`
3. `registered - desired` 即该窗口需要删除的向量（先删向量、再删登记）
4. 其余按 `isUpToDate` 判断，只对变更项重建

加 `window_id` 列就是为了这一步：没有它无法回答「这个窗口以前登记过哪些 docId」，窗口停用后会留下长达一天的幽灵向量。

### 6.4 菜品级刷新语义

`syncMenuProduct(windowId, productId)` 按三种情况分支：

| 单条快照 | 登记行状态 | 动作 |
| --- | --- | --- |
| 非空 | 无登记 / 哈希或版本不一致 | 重建这一条 |
| 非空 | 四项判据一致 | 跳过，不调 embedding |
| 空 | 有登记且 `window_id == 事件 windowId` | 删除该向量与该登记 |
| 空 | 有登记但 `window_id != 事件 windowId` | **不删**，改为按登记行的 `window_id` 做一次窗口级刷新 |

第四种分支是防止误删的关键：`docId` 固定为 `menu:{productId}`，不含窗口信息；若菜品换了窗口，用事件里的窗口去判断「快照为空」会把仍在售的菜品向量删掉，改为刷新登记行所属窗口可让数据自行收敛。

## 7. 事件消费层

### 7.1 新增类（`ai-service/.../ai/messaging/`）

| 类 | 职责 |
| --- | --- |
| `ProductSearchRefreshEvent` | `record (int version, String eventId, Long windowId, Long productId)`；`valid()` 校验 `version == 1 && windowId != null` |
| `ProductVectorRefreshConsumer` | `@Bean Consumer<ProductSearchRefreshEvent>`，按 `productId` 是否为空分流；另提供 `Consumer<ErrorMessage>` 错误处理器，把异常再抛出交给 Broker 重投 |

载荷非法时抛 `IllegalArgumentException`，不静默丢弃，让消息进入重投/死信以便排查。

### 7.2 配置

新增 `ai-service/src/main/resources/application-vector-mq.yml`，并在 `application.yml` 增加 `spring.profiles.include: vector-mq`（与 `search-service` 的 `search-mq` 用法一致）：

```yaml
spring:
  cloud:
    function:
      definition: productVectorRefresh
    stream:
      bindings:
        productVectorRefresh-in-0:
          destination: product-search-refresh-v1
          group: ai-vector-menu-v1
          content-type: application/json
          error-handler-definition: productVectorRefreshRetryError
          consumer:
            max-attempts: 1
            auto-startup: ${AI_VECTOR_EVENTS_ENABLED:true}
      rocketmq:
        binder:
          name-server: ${ROCKETMQ_NAMESERVER:127.0.0.1:9876}
        bindings:
          productVectorRefresh-in-0:
            consumer:
              consume-from-where: CONSUME_FROM_FIRST_OFFSET
              push:
                orderly: false
                max-reconsume-times: 16
```

- 消费组 `ai-vector-menu-v1` 必须与另外两个消费组不同，否则同一条消息只会被其中一个服务收到
- `max-attempts: 1` + 抛异常交给 Broker 重投，与 `search-service`、`coupon-service` 的现有约定一致，不在框架层无限重试
- `auto-startup` 作为本地开关：`AI_VECTOR_EVENTS_ENABLED=false` 时绑定存在但不启动消费，不影响服务启动
- `application.yml:56-64` 中关于 `vectorStore` 被排除出函数目录的注释需同步更新，说明消费端是显式声明 `definition` 的，与此排除项无关

## 8. 锁与并发：明确的取舍

增量**复用**现有 `ai-vector-menu-sync` 租约，但用短租约（新增 `ai.vector.menu.incremental-lock-lease-seconds`，默认 20s，需覆盖一次窗口/单条刷新的最长耗时）。拿不到租约时直接返回空、记 debug 日志、消息照常 ack。

三处有意放弃的设计：

| 放弃项 | 理由 | 代价 |
| --- | --- | --- |
| 增量并行（按窗口多把锁） | 需要两级锁与固定获取顺序，收益与复杂度不匹配 | 同一时刻只有一个增量在跑；校园规模（每天几十条变更、单条 embedding 秒级）足够 |
| 全量持锁期间补偿增量事件 | 全量取的是执行时刻的快照，与增量并发写同一 `docId` 会互相踩，必须先互斥 | 凌晨全量运行的 600s 内到达的增量事件被跳过，等下一次对账 |
| 进程内事件合并（防抖） | 合并只能省 Feign 调用，省不掉 embedding（真正的大头），却引入进程内队列与重启丢事件风险 | 批量上下架 N 条会产生 N 次单条回查，单次毫秒级 |

如果后续确实需要消除以上三项，得把全量改成「逐窗口取窗口锁」的编排、增量改为按窗口并行，改动面大约翻倍，不在本方案范围内。

## 9. 失败与兜底

| 场景 | 行为 |
| --- | --- |
| 刷新过程中商品服务/Milvus/Ollama 异常 | 抛异常 → error handler → Broker 重投，最多 16 次后进死信 |
| 租约被占（全量或另一增量在跑） | 返回空、ack、记 debug，不重投 |
| 向量库未启用（`AI_VECTORSTORE_TYPE=none`） | 直接 ack，不制造无效重投 |
| 事件重复投递 | 幂等：重新回查快照 + 哈希比对，未变则跳过 |
| 事件乱序 | 无影响：事件不带数据，消费端永远读最新快照 |
| 事件丢失 / 消费端长期不可用 | 由每日 04:10 全量对账收敛 |
| 结构版本升级（`SCHEMA_VERSION` 递增） | 全量对账会把旧结构文档全部重建 |

启动补偿与每日对账的现有实现保持不变，仅需保证它们写登记时带上 `window_id`。

## 10. 已知缺口

1. 历史行 `window_id` 为 `NULL` 期间，窗口停用后的删除依赖每日对账（回填后消失）。
2. 全量对账持锁的 600s 窗口内到达的增量事件会被丢弃，延迟到下一次对账。
3. 全量对账仍是逐窗口 Feign（`loadSourceDocuments`），事件驱动不改变这部分开销；若后续观察到压力，可再评估一次性快照接口。
4. 向量文本包含菜名、分类、档口、餐厅、位置、描述，因此**窗口改名、分类改名、餐厅换挂都会触发该窗口全部菜品重建**，这是语义正确性要求的成本，不做增量裁剪。

## 11. 验证

### 11.1 单元测试（Mockito，沿用现有 `AiVectorMenuServiceSyncTest` 风格）

- 窗口刷新只删除 `window_id` 匹配的登记，其它窗口不受影响
- 窗口停用（快照为空）时删除该窗口全部向量与登记
- 菜品快照为空且登记窗口一致时，删除单条
- 菜品快照为空但登记窗口不一致时，不删除，转为刷新登记行所属窗口
- 四项判据未变时跳过，不调用 embedding
- 拿不到租约时返回空，不触碰 Milvus
- `upsert` 写入 `window_id`
- 事件 `version != 1` 或 `windowId == null` 时抛异常

### 11.2 手工验证

1. 执行迁移，确认列与索引存在、注释字节正常
2. `POST /ai/vectors/menu/sync?force=true` 回填历史行
3. 修改一条菜名 → 数秒内 `POST /ai/vectors/menu/search` 命中新名称
4. 停用窗口 → 该窗口菜品不再出现在检索结果
5. 停掉 ai-service 后再改菜，重启后由启动补偿/对账补齐

### 11.3 迁移执行

按项目约定：先核对目标库、现有结构、重复执行风险，执行后核验结果并记录；核验编码统一用 `HEX(column_comment)`，不以终端显示为准。

## 12. 分步实施与提交

| 步骤 | 内容 | 验证 |
| --- | --- | --- |
| 1 | V9 迁移脚本 + `AiVectorDocumentDO`/`Mapper` 加 `window_id` + 全量同步写入该列 | 迁移执行核验、现有同步测试通过、回填后列非空 |
| 2 | 抽取「按范围差量」核心 + `syncMenuWindowIfIdle` / `syncMenuProductIfIdle` + 单测 | 新增单测全绿，现有测试不回归 |
| 3 | `ProductSearchRefreshEvent` + `ProductVectorRefreshConsumer` + `application-vector-mq.yml` + 开关 + 单测 | 本地起 RocketMQ 后改菜秒级生效；关闭开关时服务正常启动 |
| 4 | 更新 `ai-service/README.md` 与相关文档，说明事件驱动与兜底边界 | 文档与代码一致 |

每步完成即单独提交，提交信息中文、不合并。

## 13. 风险与回滚

| 风险 | 规避 | 回滚 |
| --- | --- | --- |
| MQ 不可用导致消费端启动报错 | `AI_VECTOR_EVENTS_ENABLED=false` 关闭消费 | 关开关即可 |
| 批量上下架瞬间产生大量单条刷新 | 单批 embedding 16 条 + 单消费者串行，天然限速 | — |
| 新增列影响现有 SQL | 所有查询显式列出字段，`upsert` 显式列名，不依赖 `SELECT *` | 删除列与索引（数据可重建） |
| 增量逻辑误删向量 | 迁窗口分支防误删 + 单测覆盖 | 执行 `force=true` 全量重建 |

新增列属于可逆变更：最坏情况下删列并跑一次全量重建即可恢复，不影响 `Milvus` 与业务库。
