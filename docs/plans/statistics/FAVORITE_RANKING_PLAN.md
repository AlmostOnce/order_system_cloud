# 学生端收藏榜单设计与实施计划

- 文档日期：2026-12-29
- 当前状态：**已实施代码与迁移（2026-12-30）**：V8 迁移已执行并核验；后端 `user-service` / `statistics-service` 与前端 `order_system_cloud_user` 已实现；后端仅 javac 静态编译、前端脚本测试通过，运行期联调（启动服务 / RocketMQ / 页面实测）待授权后执行
- 适用端：`E:/order_system_cloud_user` uni-app 学生端（仅 `CUSTOMER`）
- 关联文档：
  - 学生端销量榜与月售读模型：`docs/services/statistics/SALES_RANKING.md`
  - 收藏表与发件箱迁移：`docs/database/migrations/user_db/V11__create_user_favorites.sql`、`V12__create_favorite_event_outbox.sql`
  - 推荐侧收藏投影参考：`recommendation-service` `RecommendationFavoriteProjectionServiceImpl`

---

## 1. 背景与目标

学生端排行榜目前已落地「总榜（累计已支付份数）/ 月榜（当月已支付份数）/ 周榜（当周 ISO 自然周已支付份数）」，数据归 `statistics-service`。
本次新增「收藏榜单」，与销量榜形成互补：

- **销量榜**回答「大家买了多少」——按售出份数排名，是购买行为指标；
- **收藏榜**回答「大家喜欢 / 想尝试什么」——按人数排名，是主动偏好指标，购买门槛之外的菜品（如价格偏高、暂未尝试的菜）也有机会上榜。

本期只做学生端读榜单，不做管理端收藏报表，不改动学生收藏 / 取消收藏的既有业务规则和前端收藏按钮行为。

---

## 2. 已核实的现有资产（设计依据）

以下事实均来自 2026-12-29 源码核对，后续实现必须复用，不另起平行链路：

1. **收藏关系表 `user_db.user_favorites`**（`user-service` 所有）：
   - 字段：`favorite_id`（自增主键、游标）、`user_id`（内部用户编号）、`target_type`（`WINDOW` / `PRODUCT`）、`target_id`（窗口或菜品编号）、`created_at`。
   - 唯一键 `(user_id, target_type, target_id)`，即同一用户对同一目标最多一条有效关系。
   - **取消收藏是物理删除该行**；老收藏（早于 V12 outbox 上线前建立的关系）没有对应的 outbox 事件，`sourceVersion` 导出时为 `0`。
2. **收藏事件发件箱 `user_db.user_favorite_event_outbox`**：
   - 收藏关系变更与 outbox 行在**同一个 user_db 本地事务**写入（`UserFavoriteServiceImpl` 第 84、103 行附近）：新增收藏写 `active=1`，真实删除写 `active=0`（取消墓碑）。
   - 字段：`id`（全局递增自增，作为数值版本号 `sourceVersion`）、`user_id`、`target_type`、`target_id`、`active`、`changed_at`（毫秒精度 `DATETIME(3)`）、`published_at` 等投递状态列。
   - `FavoriteEventOutboxMapper` **没有 DELETE 语句，已发布 outbox 行不会被物理清理**，因此历史收藏 / 取消流水仍完整保存在 outbox 中，可用于历史事实回填。
3. **RocketMQ 收藏事件链路已在线**：
   - `user-service` `application.yml` 默认包含 profile `user-favorite-mq`（`user.favorite-messaging.enabled=true`）。
   - `FavoriteEventOutboxPublisher` 定时扫描未发布行并同步发送（失败保留退避重试），绑定 `favoriteChanged-out-0`，目的地主题 **`user-favorite-changed-v1`**。
   - 消息 JSON 对应 `FavoriteChangedEvent`：
     `{eventId, userId, targetType, targetId, active, changedAt}`，其中 **`eventId` 格式固定为 `favorite:<outbox自增id>`**；`changedAt` 为 `user_db` 记录的变更时间。
   - 既有消费者：推荐服务消费组 `recommendation-favorite-state-v1`，解析 `eventId` 用正则 `favorite:([1-9][0-9]{0,18})` 提取数值版本并按版本条件 upsert（`RecommendationFavoriteProjectionServiceImpl`），可直接借鉴其防乱序规则。
4. **内部只读导出接口（已存在）**：
   - `GET /internal/users/recommendations/favorites`（`FavoriteRecommendationInternalController`）：受 `X-Internal-Token` 内部令牌保护，网关不路由；按 `favoriteId` 游标分页（`limit` 1-100），返回首屏 `watermark`（`favorite_id` 上界）、观测用 `observedOutboxWatermark` 及当前仍存在的收藏关系（`active` 恒为 `true`，`sourceVersion` 为该关系最新 outbox 编号或 `0`）。
   - 注意：该接口只返回当前有效收藏，**不能单独用来恢复已取消的收藏事件或历史新增人数**；跨页缺失也不能解释为取消（各页为独立快照）。
5. **前端补全菜品信息已有成熟做法**：
   - `pages/favorites/list.uvue` 已解决「只有 `productId` 如何拿到菜名、所属窗口、图片、是否可点」：
     1. 调 `fetchProductImages(productIds)` 获取每个菜品的 `windowId` 与图片；
     2. 汇总去重后的 `windowId`，并发调 `fetchWindowMenu(windowId)` 获取各窗口菜单；
     3. 从菜单中匹配菜品得到 `productName`、可用状态 `available` 与跳转所需 `windowId`。
   - 该链路全部使用学生端公开接口，不需要新增商品服务内部接口。

---

## 3. 业务口径（已确认版）

### 3.1 榜单定义

| 榜单 | period 参数 | 统计口径 | 单位文案 | 排序规则 |
|---|---|---|---|---|
| 收藏总榜 | `ALL` | **当前净收藏人数**：此刻仍有效收藏该菜品的去重学生人数；取消收藏即扣减 | `xx 人收藏` / 标签「人收藏」 | `favoriteCount` 降序，相同则 `productId` 升序 |
| 收藏月榜 | `MONTH` | **本月新增收藏去重人数**：当月新收藏该菜品的学生人数（同一学生对同一菜品同月最多计 1 人） | `xx 人收藏` / 标签「本月收藏」 | `favoriteCount` 降序，相同则 `productId` 升序 |
| 收藏周榜 | `WEEK` | **本周新增收藏去重人数**：本周一 00:00 起新收藏该菜品的学生人数（同一学生对同一菜品同周最多计 1 人） | `xx 人收藏` / 标签「本周收藏」 | `favoriteCount` 降序，相同则 `productId` 升序 |

### 3.2 细则与边界

1. **只统计菜品收藏（`targetType = PRODUCT`）**，店铺 / 窗口收藏（`WINDOW`）不进入菜品收藏榜。
2. **月 / 周「新增」的定义**：按事件发生时间 `changed_at` 落在 `[periodStart, periodEnd)` 内的**收藏动作（`active = 1`）事实**，按 `user_hash` 去重计数。
   - 例：学生在 3 个月前收藏了某菜，本月未取消 → 计入总榜 1 人，**不计入**本月新增；本月新增榜单衡量的是当期关注热度。
   - 例：学生本周内「收藏 → 取消 → 再收藏」，事实表有 2 条 `active=1` 记录，但 `COUNT(DISTINCT user_hash)` 仍只算 **1 人**，天然防刷榜。
   - 例：学生上周收藏、本周取消 → 本周没有新的 `active=1` 事件，本周新增不变；总榜净收藏人数减 1。
3. **时间归属与时区**：一律使用 `Asia/Shanghai`（UTC+8），以 outbox 行落库时间 `changed_at` 为准；周使用 ISO 自然周（周一至周日，跨年周取 ISO 周所属年份，周键 `YYYY-Www`，与销量周榜一致）。客户端不能指定任意起止日期或历史周期。
4. **已下架 / 暂不可点菜品处理**：统计服务按 `product_id` 忠实聚合收藏数，不关心商品上下架状态；**前端补全菜单信息后，将当前不可购买（`available=false`）的菜品从展示列表过滤，并对剩余菜品重新按 1..N 连续编号名次**。这样避免已下架老菜长期霸榜占位，同时不污染底层事实数据。过滤后展示条数可能少于请求的 `limit`，页面不补假数据。
5. **数量下限与上限**：`limit` 默认 `50`，允许范围 `1-100`；只返回计数大于 0 的菜品，不补零；没有收藏时返回真实空榜 `items: []`。
6. **隐私边界**：HTTP 响应只包含聚合人数与菜品编号，绝不返回 `userId`、用户哈希或任何收藏人信息；统计库也不保存明文 `user_id`（见 §5）。

---

## 4. 总体架构与数据流

```text
学生收藏 / 取消收藏（CUSTOMER）
        ↓ 同步本地事务（user_db）
user-service：user_favorites（当前态，取消物理删） + user_favorite_event_outbox（事件流水，不删除）
        ↓ outbox 定时同步发送（已有链路，主题 user-favorite-changed-v1）
RocketMQ：user-favorite-changed-v1
        ↓ 新增独立消费组 statistics-favorite-ranking-v1
statistics-service：
        ├─ 实时消费：同一 MySQL 事务写「事实表」+「当前状态表」
        └─ 启动历史回填：从 user-service 内部只读接口拉 outbox 历史事件 + 当前有效关系快照（含 sourceVersion=0 老收藏）
        ↓ 本地聚合查询（GROUP BY + COUNT / COUNT(DISTINCT user_hash)）
Gateway → GET /api/statistics/rankings/favorites?period=ALL|MONTH|WEEK → 学生端排行榜页「收藏」类别
```

核心原则：
- 不跨库直连 `user_db`，回填与实时数据都通过 `user-service` 受保护接口 / MQ 获取；
- 事实表负责「某期有多少人新增收藏」，状态表负责「当前还有多少人净收藏」，两者分工明确、互不混用；
- 实时消费与历史回填共用同一套幂等写入方法，可并发重入、可中断续跑。

---

## 5. 用户标识保护方案（HMAC 去重哈希）

需求需要「同一用户去重计数」，但销量统计服务遵循 `statistics_db` 不保存用户身份的原则。折中方案：

- 统计服务收到 `userId` 后，在进程内计算 **`userHash = HMAC-SHA256(userId.toString(), secret)` 的 64 位小写十六进制字符串**，落库只写 `user_hash CHAR(64)`，**不落明文 `user_id`**。
- 该哈希具备确定性：同一学生同一菜品在状态表只占一行（唯一主键），在事实表去重计数 `COUNT(DISTINCT user_hash)` 中算同一用户。
- 哈希密钥通过配置注入：`statistics.favorite.hash-secret`（读取环境变量 `STATISTICS_FAVORITE_HASH_SECRET`），**禁止写死在生产代码或提交真实生产密钥到仓库**，也不在任何接口返回；本地开发默认值需在文档注明仅限开发环境。
- 密钥轮换注意：更换密钥会使新旧哈希不匹配，导致同一人重复计数；密钥一旦启用不得随意变更，如必须更换需全量重算重建状态表与事实表。

---

## 6. 数据库设计

迁移脚本规划：`docs/database/migrations/statistics_db/V8__create_favorite_ranking_tables.sql`。
强制要求：第一条可执行语句为 `SET NAMES utf8mb4;`；文件 UTF-8 无 BOM；脚本幂等（`CREATE TABLE IF NOT EXISTS`）；`statistics_service` 账号在 `V1` 中已获得 `ON statistics_db.*` 的数据库级 `SELECT/INSERT/UPDATE/DELETE` 权限，新建表自动继承，仍需执行后用应用账号实际查询验证。

### 6.1 收藏当前状态表（服务总榜净收藏人数）

```sql
CREATE TABLE IF NOT EXISTS statistics_db.statistics_favorite_states
(
    product_id      BIGINT UNSIGNED NOT NULL COMMENT '菜品编号（仅PRODUCT收藏，不含窗口收藏）',
    user_hash       CHAR(64)        NOT NULL COMMENT 'HMAC-SHA256去重用户哈希，不保存明文用户编号',
    source_version  BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '来源outbox自增编号；历史快照无事件时可为0',
    active          TINYINT(1)      NOT NULL COMMENT '当前是否仍收藏：1收藏、0已取消（保留取消墓碑防乱序复活）',
    changed_at      DATETIME(3)     NOT NULL COMMENT '最近一次状态变更业务时间，按UTC+8解释',
    created_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '统计库首次记录该关系时间',
    updated_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '统计行最后更新时间',
    PRIMARY KEY (product_id, user_hash),
    KEY idx_fav_state_active_product (active, product_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='菜品收藏当前状态投影，用于总榜当前净收藏人数';
```

- 主键 `(product_id, user_hash)` 保证同一菜品同一学生最多一行；`active=0` 行保留作为**墓碑**，避免迟到的旧 `active=1` 事件把已取消的收藏重新「复活」。
- 总榜查询走 `(active, product_id)` 或主键前缀索引；在 `active=1` 的组内主键已按 `(product_id, user_hash)` 唯一，因此 `COUNT(*)` 就是精确去重人数。

### 6.2 收藏事件事实表（服务月榜 / 周榜新增人数）

```sql
CREATE TABLE IF NOT EXISTS statistics_db.statistics_favorite_events
(
    event_id        VARCHAR(40)     NOT NULL COMMENT '稳定收藏事件键，格式favorite:{outbox自增id}',
    source_version  BIGINT UNSIGNED NOT NULL COMMENT 'outbox自增编号，作为状态更新数值版本',
    product_id      BIGINT UNSIGNED NOT NULL COMMENT '被收藏菜品编号，仅记录PRODUCT类型',
    user_hash       CHAR(64)        NOT NULL COMMENT 'HMAC-SHA256去重用户哈希',
    active          TINYINT(1)      NOT NULL COMMENT '本次事件动作：1收藏、0取消；月/周新增只统计active=1',
    changed_at      DATETIME(3)     NOT NULL COMMENT '用户库发件箱记录的业务变更时间，UTC+8',
    created_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '统计服务落库时间',
    PRIMARY KEY (event_id),
    UNIQUE KEY uk_fav_event_version (source_version),
    KEY idx_fav_event_window (active, changed_at, product_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='收藏与取消不可变事件事实，用于自然月/自然周新增收藏去重人数';
```

- `event_id` 主键 + `source_version` 唯一键双重保证同一 outbox 事件不会落两行（同键不同载荷属于异常冲突，不应静默覆盖，重放前先校验）。
- 月 / 周查询 `WHERE active=1 AND changed_at >= start AND changed_at < end GROUP BY product_id` 命中 `(active, changed_at, product_id)` 索引，只扫描当期区间。

### 6.3 回填进度元数据表（支持断点续跑）

```sql
CREATE TABLE IF NOT EXISTS statistics_db.statistics_favorite_backfill_meta
(
    meta_id              TINYINT UNSIGNED NOT NULL COMMENT '固定单行主键，值为1',
    last_event_id        BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '已从outbox回放到的事件自增编号上界',
    snapshot_completed   TINYINT(1)      NOT NULL DEFAULT 0 COMMENT '当前有效收藏快照是否已补齐（用于老收藏sourceVersion=0）',
    backfill_completed_at DATETIME       NULL DEFAULT NULL COMMENT '首次全量回填完成时间，空表示尚未完成',
    updated_at           DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '元数据更新时间',
    PRIMARY KEY (meta_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='收藏榜历史回填进度元数据';
```

---

## 7. 实时投影写入、幂等与乱序规则

### 7.1 消费配置（沿用统计服务现有 Stream 风格）

在 `application-statistics-mq.yml` 的 `function.definition` 追加 `favoriteStatisticsChanged`，新增绑定：

- `favoriteStatisticsChanged-in-0`：`destination: user-favorite-changed-v1`，`group: statistics-favorite-ranking-v1`（独立于推荐服务消费组，互不影响），`content-type: application/json`；
- 重试与告警沿用现有 `error-handler-definition: salesStatisticsRetryError`（`SalesStatisticsMessaging.salesStatisticsRetryError()`），`max-attempts: 1`，RocketMQ `max-reconsume-times: 16`，`consume-from-where: CONSUME_FROM_FIRST_OFFSET`，`orderly: false`。

### 7.2 消息处理流程

1. 参数校验：解析 JSON 为 `FavoriteChangedMessage`（字段与事件一致），校验 `eventId` 匹配 `favorite:([1-9][0-9]{0,18})`、`userId > 0`、`targetId > 0`、`active != null`、`changedAt != null`；格式非法直接抛错进入重试 / 死信，不猜测修复。
2. 类型过滤：**若 `targetType != "PRODUCT"`（即 `WINDOW` 店铺收藏），直接返回确认消费**，不写入任何统计表。
3. 计算 `userHash`（HMAC-SHA256），解析 `sourceVersion` 数值。
4. 在同一个本地 `@Transactional` 事务中执行：
   - **事实表写入**：`INSERT IGNORE INTO statistics_favorite_events (...) VALUES (...)`；若因 `uk_fav_event_version` 冲突命中（理论上与 event_id 同源同值，不会异值），冲突时回查比对 `product_id/user_hash/active/changed_at` 一致性，不一致则抛异常回滚交 MQ 重试。
   - **状态表版本保护 upsert**（关键：版本比较放在 SQL 内用行锁原子完成，不做 Java 先查后写，避免多实例并发覆盖）：
     ```sql
     INSERT INTO statistics_favorite_states
         (product_id, user_hash, source_version, active, changed_at)
     VALUES (#{productId}, #{userHash}, #{sourceVersion}, #{active}, #{changedAt})
     ON DUPLICATE KEY UPDATE
         active = IF(VALUES(source_version) > source_version, VALUES(active), active),
         changed_at = IF(VALUES(source_version) > source_version, VALUES(changed_at), changed_at),
         source_version = GREATEST(source_version, VALUES(source_version))
     ```
     任何 SQL 异常向外抛出触发 Broker 重投；消息重复投递时 `INSERT IGNORE` 与版本条件 upsert 均幂等吸收。

### 7.3 为什么事实表允许乱序到达、总榜却绝对防乱序

- **总榜读状态表**：状态表严格按 `source_version` 数值比较更新，`active=false` 墓碑行保留，因此旧收藏事件晚到也不能覆盖更新的取消状态，总榜净收藏人数精确无误。
- **月 / 周榜读事实表**：事实表记录「某人在某时刻确实发生过一次收藏动作」这一历史事实。即使事件 `id=10`（周三收藏）比 `id=11`（周四取消）晚一天到达统计服务，`id=10` 仍然是周三真实发生的新增收藏，写入事实表后计入周三所属周期的 `COUNT(DISTINCT user_hash)` 完全正确；同一人同周期再重复收藏也被 DISTINCT 去重，不会虚增人数。

---

## 8. 历史回填方案（冷启动 + 老收藏兼容）

### 8.1 需要解决的两个缺口

1. **历史月 / 周新增人数**：上线前已经发生的收藏在 `user_favorite_event_outbox` 中有完整流水，但统计库事实表为空；且部分可能已在 MQ 中被消费过（独立消费组 `CONSUME_FROM_FIRST_OFFSET` 会从头拉 Broker 消息，但 Broker 消息保留期有限，历史早期消息可能已过期）。因此**不能只靠 MQ 历史消息，必须从 `user-service` outbox 表导出**。
2. **V12 之前的老收藏（`sourceVersion=0`）**：这部分当前仍有效的收藏关系在 outbox 中没有事件，只通过 outbox 回放会漏掉总榜净收藏人数，必须用现有关系导出接口补齐。老收藏不伪造收藏时间事实，**只计入总榜，不计入历史月 / 周新增人数**（即月 / 周新增人数的完整统计起点为 V12 outbox 上线之后）。

### 8.2 `user-service` 新增内部只读接口（仅此一个新增后端接口）

新增 `GET /internal/users/favorite-events`（建议放在独立内部 Controller，路径网关不路由，强制 `InternalScopeTokenVerifier.verify(token)`）：

- 请求参数：
  - `afterId`（默认 `0`，游标，取 `id > afterId`）；
  - `watermark`（首屏不传，服务端取首屏 `MAX(id)` 并返回；后续页必须原样传回，只读 `id <= watermark` 的固定范围，防止边写边漏）；
  - `limit`（默认 `200`，范围 `1-500`，SQL 多查 1 条判断 `hasMore`）。
- 响应 VO：
  `{watermark, items: [{id, userId, targetType, targetId, active, changedAt}], nextCursor, hasMore}`。
- SQL 要求：Mapper 注解原生 SQL，`ORDER BY id ASC LIMIT #{limit}`，只读 `user_db.user_favorite_event_outbox`；页大小硬上限校验；不返回异常详情中的用户编号。

当前有效关系快照**直接复用已有接口** `GET /internal/users/recommendations/favorites`（已有 `X-Internal-Token` 保护、分页、`watermark` 与逐关系 `sourceVersion`），不在 `user-service` 重复造一套快照接口。

### 8.3 统计侧回填执行步骤

由 `FavoriteBackfillService` 在**服务启动就绪后后台异步执行**（失败指数退避重试，不阻塞统计服务启动与健康检查；每轮处理一页即提交事务并推进 `last_event_id`，可随时中断续跑）：

1. **阶段一（outbox 事件回放）**：
   - 读取 `statistics_favorite_backfill_meta`（不存在则 `INSERT IGNORE` 初始化 `meta_id=1` 行）；若 `last_event_id = 0` 且尚未开始，首页不传 `watermark` 捕获上界，将上界暂存内存 / 本地进度，循环按 `afterId = last_event_id` 拉取页。
   - 每页数据在**同一本地事务**内逐条调用与实时消费相同的投影写入方法（事实 `INSERT IGNORE` + 状态版本条件 upsert；HMAC 哈希转换一致；`WINDOW` 事件跳过），成功后更新 `last_event_id = 页末 id`。
   - 拉至 `nextCursor == null`（无下一页）即阶段一完成。注意：outbox 中 `sourceVersion` 小于某关系最新事件的历史页乱序到达时，事实照常落库（按事实真实发生处理），状态表由版本号保护只保留最新态。
2. **阶段二（当前有效关系快照补齐老收藏）**：
   - 若 `snapshot_completed = 0`，调用 `/internal/users/recommendations/favorites` 按 `favoriteId` 游标分页读取当前有效关系。
   - 对每条关系：`sourceVersion > 0` 的说明已有真实 outbox 事件（阶段一或实时消费已处理，或正在投递），以 `sourceVersion` 版本写入状态表（版本保护自然去重）；`sourceVersion = 0` 的老收藏以 `sourceVersion = 0` 写入状态表（`active=true`，`changed_at` 取关系 `created_at`）。
   - **老收藏只写状态表、不写事实表**：一是没有真实 outbox 事件 ID 可用，二是伪造事件或统一使用 `source_version=0` 会撞事实表 `uk_fav_event_version` 唯一键；老收藏因此只贡献总榜净收藏人数，不进入月 / 周新增人数。
   - 全部页拉完后将 `snapshot_completed = 1`（注意：快照页为独立快照，读取期间新发生的取消由实时事件版本保护最终收敛；跨页未出现的关系不解释为删除）。
3. **阶段三（完成标记）**：写 `backfill_completed_at = CURRENT_TIMESTAMP`，之后完全依赖实时 MQ 消费增量更新；阶段一完成后定期（例如每 5 分钟）可对未消费的空档再做一次轻量 outbox 追赶，作为 MQ 长时间不可用时的兜底（可选，非必须，因 MQ 消息重投与死信对账已覆盖常规故障）。

**实时消费与回填并行安全**：两者使用同一把按主键行锁序列化的 upsert SQL 和同一个 `event_id` 唯一键，不依赖执行先后；无需停服或暂停用户收藏。

---

## 9. 学生端 HTTP 接口契约

### 9.1 查询接口

`GET /api/statistics/rankings/favorites`

- 权限：`@PreAuthorize("hasRole('CUSTOMER')")`（类级或方法级；统计安全配置仅放行认证后的 CUSTOMER）。非顾客角色 403，未登录 401。
- 请求参数：
  - `period`：可选，默认 `ALL`；取值 `ALL`（收藏总榜）/ `MONTH`（收藏月榜）/ `WEEK`（收藏周榜），忽略大小写与首尾空白；非法值返回 400「榜单周期仅支持 ALL、MONTH 或 WEEK」。
  - `limit`：可选，默认 `50`，范围 `1-100`；越界返回 400「榜单数量应在 1 到 100 之间」。
- 响应 VO：`FavoriteRankingVO`

  ```json
  {
    "code": "COMMON_000",
    "data": {
      "period": "MONTH",
      "periodKey": "2026-12",
      "updatedAt": "2026-12-29T09:30:00Z",
      "items": [
        { "rank": 1, "productId": 12, "favoriteCount": 86 }
      ]
    }
  }
  ```

  - `period`：回显归一化后的周期代码，方便客户端校验响应与当前选中 tab 是否匹配；
  - `periodKey`：`ALL` 为 `ALLTIME`，`MONTH` 为 `YYYY-MM`，`WEEK` 为 `YYYY-Www`；
  - `updatedAt`：该期榜单查询对应的最新数据更新时间（UTC ISO 字符串，空榜取当前时间）；
  - `items`：`rank` 由服务端从 1 连续编号（前端过滤不可点菜品后按展示顺序重编号，保证界面名次连续），`favoriteCount` 为人数（总榜为净人数，月 / 周为新增去重人数）。

### 9.2 聚合 SQL 口径

- 总榜（`period=ALL`）：
  ```sql
  SELECT product_id, COUNT(*) AS favorite_count
  FROM statistics_favorite_states
  WHERE active = 1
  GROUP BY product_id
  ORDER BY favorite_count DESC, product_id ASC
  LIMIT #{limit}
  ```
- 月榜 / 周榜（`period=MONTH` / `WEEK`）：
  ```sql
  SELECT product_id, COUNT(DISTINCT user_hash) AS favorite_count
  FROM statistics_favorite_events
  WHERE active = 1 AND changed_at >= #{startTime} AND changed_at < #{endTime}
  GROUP BY product_id
  ORDER BY favorite_count DESC, product_id ASC
  LIMIT #{limit}
  ```
  区间由服务端计算：`MONTH` 为当月 1 日 00:00:00 至次月 1 日 00:00:00；`WEEK` 为本周一 00:00:00 至下周一 00:00:00（`IsoFields.DAY_OF_WEEK` 计算周一偏移，避免主机默认时区影响）。

---

## 10. 前端设计（uni-app 学生端）

### 10.1 页面结构（避免一排塞五个 tab）

`pages/ranking/ranking.uvue` 采用「类别 + 周期」两个正交维度，不增加底部 tabbar 项：

- **类别切换**：在橙色页头下方（或橙色页头内标题区）放置「销量榜 / 收藏榜」分段切换，文案简短，样式延续直角平铺橙色页头，选中态白底深橙字（若放页头外）或白字下划线（若放页头内），与现有「总榜 / 月榜 / 周榜」视觉层级区分。
- **周期 tab**：沿用现有「总榜 / 月榜 / 周榜」三个 tab 行，在收藏类别下分别对应收藏总榜、收藏月榜、收藏周榜。
- 状态模型：`category: 'SALES' | 'FAVORITE'`（默认 `SALES`），`period: 'ALL' | 'MONTH' | 'WEEK'`（默认 `ALL`）。两个维度任一变化都触发对应接口重新请求。

### 10.2 文案映射（遵循「前端页面文案克制」约定）

| 位置 | 销量榜（总/月/周） | 收藏榜（总/月/周） |
|---|---|---|
| 页头右侧范围 | `累计已支付 · TOP 50` / `本月已支付 · TOP 50` / `本周已支付 · TOP 50` | `当前净收藏 · TOP 50` / `本月新增收藏 · TOP 50` / `本周新增收藏 · TOP 50` |
| 数字下方标签 | `累计售出` / `本月售出` / `本周售出` | `人收藏`（三个周期统一用 `人收藏`，口径由范围文字表达） |
| 空榜标题 / 说明 | 现有销量文案 | 总榜：`还没有人气收藏` / `有菜品被收藏后，就会出现在这里。`；月/周：`本期还没有新增收藏` / `有新收藏后，就会出现在这里。` |
| 底部说明 | 待支付、已取消订单不计入 | 按当前净收藏人数统计（总榜）/ 同一菜品按去重人数统计，取消后再次收藏不重复计数（月、周）——一句话即可，不复述设计原因 |

空状态与错误反馈一句话讲清，不在页面上放统计原理说明。

### 10.3 菜品信息与图片补全、名次重排

1. 请求 `fetchFavoriteRanking(period)` 得到 `items[{rank, productId, favoriteCount}]`；空数组直接结束。
2. 调 `fetchProductImages(productIds)` 获取各菜品所属 `windowId` 与图片 URL（复用 `api/product.uts` 已有封装）。
3. 对去重后的 `windowId` 并发调用 `fetchWindowMenu(windowId)`（复用收藏列表页补全逻辑，建议抽成共享工具函数供 `pages/favorites/list.uvue` 与排行榜页共用，避免两处维护两份菜单匹配代码）。
4. 从菜单匹配菜品：取 `productName`、菜单对应 `windowId`、图片；`available=false`（下架、窗口停用或菜单中不存在）的条目剔除。
5. 对保留条目按原顺序重新赋 `rank = 1..N`，渲染时前三名沿用金银铜牌 SVG，点击沿用 `openWindow` 跳转 `/pages/menu/menu?windowId=xx&productId=yy`（仅 `CUSTOMER` 可点，非顾客角色禁用点击并置灰，沿用现有规则）。

### 10.4 并发、刷新与异常

- 延续销量榜的请求序号 `rankingRequestSeq` 机制：任何「切类别、切周期、重新进入页面、下拉刷新」都递增序号，旧响应一律丢弃。
- 切换类别或周期：清空当前列表与图片、清空错误文案、显示加载态，不把销量榜的行留在「人收藏」标签下。
- 下拉刷新：当前榜单刷新失败时保留旧列表并提示错误原因；首次加载失败显示错误与空态；窗口 / 菜品信息补全失败不伪造菜名，按页面提示稍后重试。
- `api/ranking.uts` 新增 `fetchFavoriteRanking(period: string): Promise<FavoriteRankResult>`，解析时严格校验 `favoriteCount >= 1` 整数、连续名次（与销量榜解析校验风格一致）。

---

## 11. 代码改动清单（实施时执行）

### 11.1 `order_system_cloud` 后端仓库

**`user-service`**（新增内部只读导出，不改收藏业务逻辑）：
- 新建 `controller/UserFavoriteEventInternalController.java`：`GET /internal/users/favorite-events`，内部令牌校验、参数边界。
- 新建 `vo/FavoriteEventExportPageVO.java`：分页响应 record，详细中文注释游标与水位线语义。
- 修改 `mapper/FavoriteEventOutboxMapper.java`：新增按 `id` 区间游标分页的原生 SQL 查询（全参数 `#{}` 绑定）。
- 新建 `service/FavoriteEventExportService.java` 与 `impl/FavoriteEventExportServiceImpl.java`：上限校验与分页组装。

**`statistics-service`**：
- 配置：`src/main/resources/application-statistics-mq.yml` 增加 `favoriteStatisticsChanged` 绑定与 RocketMQ consumer 参数；`application.yml` 增加 `statistics.favorite.hash-secret`（读取 `STATISTICS_FAVORITE_HASH_SECRET`）及 user-service 内部基础地址配置（确认是否已有 user-service Feign / base-url 配置可复用，不重复定义）。
- `messaging`：新建 `FavoriteStatisticsMessage.java`（事件 record）与 `FavoriteStatisticsMessaging.java`（消费 Bean、格式校验、`PRODUCT` 过滤、调用投影服务）。
- `model` + `mapper`：新建 `FavoriteStateDO`、`FavoriteEventDO`、`FavoriteBackfillMetaDO`，以及 `FavoriteRankingMapper`（状态版本保护 upsert、事实 `INSERT IGNORE`、总榜与月/周榜聚合查询 SQL）与 `FavoriteBackfillMapper`（元数据读写）。
- `client`：新建 user-service 内部导出 Feign 客户端（或直接封装 HTTP 调用并注入内部令牌，遵循项目现有 Feign `X-Internal-Token` 透传风格，参考 `RecommendationFavoriteSourceClient` 写法）。
- `service` / `service/impl`：新建 `FavoriteRankingService(Impl)`（周期校验、区间计算、聚合查询装配 VO）、`FavoriteProjectionService(Impl)`（事务幂等落库、哈希计算）、`FavoriteBackfillService`（启动后台回填 + 退避重试 + 断点续跑）。
- `controller`：修改 `SalesStatisticsController` 或新建 `FavoriteStatisticsController`（建议新建 `FavoriteStatisticsController`，`@RequestMapping("/statistics/rankings")` 下挂 `/favorites`，职责单一）。
- `vo`：新建 `FavoriteRankingVO` record。
- 测试：新建对应 JUnit 单测（详见 §13）；全部新增和修改代码配套详细中文注释，说明并发、幂等、版本比较、异常重试原因。

### 11.2 `order_system_cloud` 文档与数据库迁移

- 新增 `docs/database/migrations/statistics_db/V8__create_favorite_ranking_tables.sql`（`SET NAMES utf8mb4;` 首条、UTF-8 无 BOM、可重跑）。
- 更新：`docs/services/statistics/SALES_RANKING.md`（或新建 `FAVORITE_RANKING.md` 并互相关联）、`docs/database/DATA_DICTIONARY.md`、`docs/database/SERVICE_DATABASE_INVENTORY.md`、`statistics-service/README.md`、`docs/architecture/api/API_DOCS.md`、`docs/plans/statistics/ADMIN_STATISTICS_EXPANSION_PLAN.md`（跨域指标归属表注明收藏榜口径）。
- 按 AGENTS 约定执行 V8 到开发库（本机 `127.0.0.1:9095` Windows MySQL80，root 密码 `root`）并核验：`SHOW CREATE TABLE`、索引、中文注释 `HEX` 前两个字节为 `E4-E9` 段无二次编码、应用账号读写权限、脚本重跑无报错。

### 11.3 `order_system_cloud_user` 前端仓库

- 修改 `api/ranking.uts`：新增 `FavoriteRankItem` / `FavoriteRankResult` 类型与 `fetchFavoriteRanking(period)`。
- 新建共享工具（如 `common/product-enrich.uts`）：抽取 `pages/favorites/list.uvue` 的「`fetchProductImages` + `fetchWindowMenu` 批量补全菜品」逻辑并复用；同步修改 `pages/favorites/list.uvue` 调用该工具，保持原行为不变。
- 修改 `pages/ranking/ranking.uvue`：增加「销量榜 / 收藏榜」切换与对应状态、文案、补全和过滤重排逻辑。
- 修改测试脚本 `scripts/test-sales-ranking.cjs`（或新增 `scripts/test-favorite-ranking.cjs`）覆盖收藏榜接口参数、榜单切换、菜品过滤重排、失败保留旧数据等场景；更新 `DESIGN.md`、`UX-CONTRACT.md`。

---

## 12. 性能与容量评估

- **数据规模**：收藏事件频率远低于订单支付；即使累计数十万行事实，月 / 周查询只扫当期 `(active, changed_at, product_id)` 索引区间并做 `COUNT(DISTINCT user_hash)`，单次查询预计毫秒级至几十毫秒。
- **是否使用 Redis**：一期**不使用 Redis 缓存收藏榜**，MySQL 查询即权威，避免引入类似销量总榜的 ZSet 版本对账与重建复杂度。后续若并发查询压力增大，可加 `statistics:favorite:ranking:{period}:{periodKey}` 短 TTL（如 30 秒）缓存，TTL 过期自然刷新，不影响事实正确性。
- **回填速度**：单页默认 200 条，页内同事务批量写入、页间提交事务，避免长事务锁表；回填期间实时查询始终可用（未回填完的历史周数据在回填完成后自动准确，前端页面在功能正式发布前完成回填即可）。

---

## 13. 测试与验收清单

### 13.1 后端单元测试（实施阶段编写；Maven 执行须用户明确授权）

1. **权限与参数**：未带 JWT 401；非 `CUSTOMER` 角色 403；`limit=0`、`limit=101` 400；`period=DAY` 返回 400 且不静默回落 `ALL`；缺省参数等价于 `period=ALL&limit=50`。
2. **幂等与去重**：
   - 同一事件投递两次 → 事实表仅一行、状态表不变；
   - 同周同一用户「收藏 → 取消 → 再收藏」→ 月 / 周榜该用户只贡献 1 人，总榜净人数为 1；
   - 同一用户三个不同菜品收藏 → 各菜品分别计 1 人，互不串菜；
   - `WINDOW` 类型收藏事件 → 完全不写事实表和状态表。
3. **乱序保护**：
   - 先消费 `id=12` 的 `active=false` 取消墓碑，再消费迟到的 `id=11` 的 `active=true` 收藏 → 状态表 `active` 保持 `0`，总榜不加人；
   - 反之先消费旧 `id=11` 再消费新 `id=12` → 结果一致；
   - 快照回填 `sourceVersion=0` 的老收藏遇到已有 `sourceVersion>0` 的状态行 → 不覆盖新状态。
4. **周期边界**：跨月零点、跨周周一零点（`Asia/Shanghai`）、跨年 ISO 周（如 2027-01-01 归属 `2026-W53`）事件计入正确月 / 周区间，与 SQL `YEARWEEK(...,3)` 口径一致；`changed_at` 边界左闭右开（恰好等于下周期起点的事件只算下周期）。
5. **HMAC 哈希**：同一 `userId` 每次哈希一致，不同 `userId` 哈希不同；数据库列与接口 JSON 中均不包含明文 `userId`。
6. **回填**：模拟首屏水位线固定后又有新写入，游标分页不漏行；回填中途失败后重跑不重复计数；老收藏（`sourceVersion=0`）进入总榜但不进入月 / 周新增人数。

### 13.2 前端脚本测试

- `fetchFavoriteRanking` 请求路径为 `/statistics/rankings/favorites?period=...&limit=50` 且 `auth=true`；
- 切换「销量 / 收藏」类别与「总榜 / 月榜 / 周榜」周期发起对应请求，乱序慢响应不覆盖新选择；
- 菜品补全中下架菜品被剔除且剩余行名次重排为 1、2、3 连续；`favoriteCount` 与「人收藏」标签正确显示；
- 下拉刷新失败保留旧列表并提示错误；登录失效跳转登录页。

### 13.3 运行期联调（需用户允许启动 / 重启服务后执行）

1. 核对 RocketMQ 中 `user-favorite-changed-v1` 主题存在，新消费组 `statistics-favorite-ranking-v1` 订阅成功。
2. 用学生测试账号收藏 / 取消若干菜品，观察：
   - 总榜人数在收藏后增加、取消后减少；
   - 同一人取消后再收藏，周榜新增人数不重复上涨；
   - 窗口店铺收藏不影响菜品收藏榜；
   - 与推荐服务既有消费互不干扰（`recommendation-favorite-state-v1` 正常消费）。
3. 核对页面真实展示与数据库手工 SQL 查询结果一致。

---

## 14. 实施顺序与回滚

**推荐上线顺序**：
1. 编写并执行 `V8` 数据库迁移（只建新表，对线上现有功能零影响）。
2. 部署 `user-service` 新增内部 outbox 导出接口（纯只读新增，不改变现有接口）。
3. 部署 `statistics-service`（包含消费、投影、回填与查询接口）：启动后后台自动回填，实时消费同时开启；回填完成后再做数据核对。
4. 发布学生端前端版本（新增「收藏榜」入口）。若前端先发而后端未就绪，收藏榜会提示获取失败，因此**后端必须先于前端发布**。

**回滚方案**：
- 前端回滚隐藏「收藏榜」入口即可，销量三榜完全不受影响；
- 后端回滚只需回退 `statistics-service` 新版本；新建的三张统计表和 outbox 导出接口为纯增量，可保留在库中不删（不影响其他任何表），消费组停止后不再写入，随时可重新上线续跑。

---

## 15. 风险与默认决策记录

| 项 | 风险 / 背景 | 本方案默认决策（如有异议实施前提出） |
|---|---|---|
| 老收藏历史新增人数不可还原 | V11 时期部分老关系没有 outbox 事件，`created_at` 虽存在但无法还原当时是否反复取消重收 | 老收藏只计入总榜净收藏人数，月 / 周新增人数从 outbox 记录起点统计，不用 `created_at` 伪造新增事实 |
| 统计库用户标识隐私 | 去重人数需要识别同一用户，但统计库惯例不存用户 ID | 存带密钥的 HMAC-SHA256 哈希 `user_hash`，密钥由环境变量注入且上线后固定 |
| 下架菜品占位 | 高收藏下架老菜占用前 50 名额且不可点 | 统计侧忠实聚合，前端补全后过滤不可点菜品并重排名次 |
| 快照回填一致性 | 现有关系导出接口各页是独立快照，跨页变化不能解释为取消 | 快照只用于补齐 `active=1` 当前关系且按 `source_version` 保护；任何取消都以 outbox / MQ 的 `active=false` 事件为准收敛 |
| 页内名次连续性 | 过滤下架菜品后服务端返回的 rank 会断号 | 前端按最终展示顺序重排 1..N，后端 rank 仅作为排序结果参考 |

---

## 16. 实施任务拆解（待用户确认文档后执行）

1. `[x]` 编写并核对 `V8__create_favorite_ranking_tables.sql`，备份核对后在开发库执行、验证权限与注释 HEX。
2. `[x]` `user-service` 新增 `/internal/users/favorite-events` 只读导出接口与单测（未获授权不运行 Maven，用 javac 静态编译核对）。
3. `[x]` `statistics-service` 实现配置、MQ 消费、哈希与投影事务、聚合 SQL、查询 Controller/VO。
4. `[x]` `statistics-service` 实现 user-service 内部客户端与后台断点续跑回填服务。
5. `[x]` 后端文档同步（`DATA_DICTIONARY`、`SALES_RANKING`/新建 `FAVORITE_RANKING`、`README`、`API_DOCS` 等）。
6. `[x]` 前端 `product-enrich` 工具抽取复用、`api/ranking.uts` 新接口、`ranking.uvue` 类别与周期切换、文案与过滤重排。
7. `[x]` 前端脚本测试与文档（`DESIGN.md`、`UX-CONTRACT.md`）更新。
8. `[ ]` 在用户授权运行 / 重启服务后执行运行期端到端联调，并如实记录验证结果。
