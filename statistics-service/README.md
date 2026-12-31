# statistics-service 销量统计服务

> 已支付订单销量与销售额的读模型投影服务：MySQL 事实表 + 累计/月度汇总 + 日/月预聚合 + Redis ZSet 排行缓存 + 管理端报表短时缓存。默认端口 `9111`，数据库 `statistics_db`，消费订单支付销量事件与收藏变更事件，是全系统唯一销量口径所有者（退款不减少销量），并统一提供管理端经营报表与学生端销量榜/收藏榜；推荐服务只读其内部接口。

## 模块定位与职责边界

- 销量事实的唯一口径：累计榜（ALL）与自然月（MONTH）双周期，按窗口与菜品两级汇总；原始购买份数不因退款减少。
- 经营报表的唯一口径：按首次支付时间与操作者数据范围聚合销售额、订单数、份数与客单价，退款不冲减。
- 对外只输出销量榜、收藏榜、月售数字与经营报表聚合值，不返回订单、用户或支付明细。
- 收藏榜口径：总榜为当前净收藏人数（`active=1` 状态行数，取消即减），月榜/周榜为当期新增收藏去重人数（事实表 `active=1` 按 `user_hash` 去重）；只统计 `PRODUCT` 菜品收藏，统计库不存明文 `user_id`（只存 HMAC-SHA256 哈希）。详见 `docs/services/statistics/FAVORITE_RANKING.md`。
- Redis ZSet 榜单是缓存而非事实：版本对账失败即从 MySQL 全量重建。
- 日/月预聚合表（`statistics_preagg_*`）是事实表的派生读模型：事实表始终是权威口径，预聚合只覆盖已封账的完整自然日/自然月，未覆盖区间自动回退事实表实时聚合；对账任务发现差异时告警日志并重算修复。
- 管理端报表短时缓存按「范围指纹 + 区间 + 粒度 + 对比项」做键，支付/退款投影提交后递增版本使旧缓存失效；缓存不可用时直接回源数据库，不影响正确性。

## 技术栈与运行参数

| 类别 | 内容 |
|---|---|
| 框架 | Spring Boot Web / Security / OAuth2 Resource Server（jose）、Actuator |
| 微服务 | Nacos Discovery、OpenFeign + LoadBalancer、Spring Cloud Stream RocketMQ |
| 数据 | MyBatis-Plus 3.5.8（14 张表全部注解 SQL）、Druid、MySQL `statistics_db`（默认 `127.0.0.1:9095`） |
| 缓存 | Redis + Redisson（显式引入 `redisson-spring-boot-starter` 与 `redisson-spring-data-35`，榜单重建依赖其锁实现） |
| 定时任务 | `@EnableScheduling`；榜单对账默认 300 秒；预聚合回填/增量/近端重建/对账四类任务（见「配置项清单」） |

- 端口 `9111`（固定）；`spring.profiles.include: statistics-mq`；MQ 消费 binding 均 `max-attempts:1`、`CONSUME_FROM_FIRST_OFFSET`、`max-reconsume-times:16`，并绑定显式重抛错误的 `salesStatisticsRetryError`。
- 会话时区 `+08:00`；JWT 与黑名单配置同其他资源服务（本服务不把 subject 换内部 ID，直接使用验签后的 Jwt）。
- 消息开关 `statistics.messaging.enabled`。

## 代码结构与分层

| 类 | 职责 |
|---|---|
| `SalesStatisticsController` | 学生查询端点：销量榜、窗口月售、菜品月售 |
| `FavoriteStatisticsController` | 学生收藏榜端点（`/statistics/rankings/favorites`），仅 `CUSTOMER`，支持 `period=ALL|MONTH|WEEK` 与 `limit=1-100` |
| `FavoriteRankingService` | 收藏榜查询：周期校验、`Asia/Shanghai` 自然月/ISO 自然周区间计算、聚合结果装配 VO |
| `FavoriteProjectionService` | 收藏事件与历史快照投影：HMAC 哈希、事实表 `INSERT IGNORE` + 载荷比对、状态表版本条件 upsert |
| `FavoriteBackfillService` | 启动后台回填：发件箱历史事件分页回放 + 当前有效收藏快照补齐老收藏，断点续跑与指数退避重试 |
| `FavoriteRankingMapper` / `FavoriteBackfillMapper` | 收藏事实/状态 upsert、总榜与月周聚合 SQL、回填元数据读写 SQL |
| `FavoriteStatisticsMessaging` | 收藏变更事件 Consumer（`user-favorite-changed-v1` / `statistics-favorite-ranking-v1`），校验格式并过滤 `WINDOW` |
| `FavoriteStatisticsSourceClient` | 调用 user-service 内部导出接口（`favorite-events` 与 `recommendations/favorites`）的 Feign 契约 |
| `AdminSalesReportController` | 管理端经营报表、轻量概览与 CSV 导出端点（`/statistics/admin/sales-report`、`/overview`、`/sales-report/export`），按角色与数据范围授权 |
| `AdminProductRankingController` | 管理端菜品销量排行端点（`/statistics/admin/product-ranking`），支持 `sort=quantity|amount` |
| `AdminHourlyDistributionController` | 管理端时段与餐次分布端点（`/statistics/admin/hourly-distribution`） |
| `AdminChannelDistributionController` | 管理端支付渠道分布端点（`/statistics/admin/channel-distribution`），无渠道归 `UNKNOWN` |
| `AdminSalesReportService` | 经营报表：范围解析、区间校验、金额/份数/退款聚合、净额与客单价计算、概览与导出 |
| `AdminProductRankingService` | 菜品销量排行：按份数或明细行金额合计排序，只为命中组合补最新菜名，返回 `amountComplete` |
| `AdminHourlyDistributionService` | 时段分布：按小时聚合金额与份数并累加四个餐次，缺失小时补零 |
| `AdminChannelDistributionService` | 渠道分布：金额与份数分查询按渠道合并，计算销售额占比 |
| `AdminReportSupport` | 管理端统计共享支撑：范围解析、区间校验（预聚合覆盖后自动放宽上限）、趋势粒度白名单、档口/食堂名称补全、范围指纹 `scopeFingerprint` |
| `AdminReportCsvWriter` | 经营报表 CSV 生成：UTF-8 BOM、分段结构（含退款/净额列）、转义与公式注入防护 |
| `AdminReportCacheService` | 管理端报表短时缓存：版本化键（`statistics:report:cache:{version}:...`）、SHA-256 指纹键、反序列化失败按未命中、事务提交后失效版本 |
| `AdminReportExportGuard` | 导出频次限制：按操作者固定窗口计数，超限抛 429；Redis 不可用时放行并告警 |
| `StatisticsPreAggregationService` / `Impl` | 预聚合覆盖判断（`granularity` 返回 DAY/MONTH/NONE）、按粒度选择预聚合键并读取各维度聚合 |
| `StatisticsPreAggregationWriter` | 单事务重算单个自然日/自然月：先删后插四类预聚合行（销售、时段、菜品、渠道） |
| `StatisticsPreAggregationJobs` | 定时任务：历史回填、按日增量、近端重建、与事实表对账（差异告警并重算修复） |
| `StatisticsPreAggregationMapper` | 预聚合元数据、删除、物化（`INSERT ... SELECT ... ON DUPLICATE KEY UPDATE`）、查询与对账 SQL |
| `ManagementAuditLogger`（公共组件） | 导出审计：记录 `REPORT_EXPORT` 动作、操作者、区间参数与成功/失败错误码 |
| `StatisticsScopeResolver` | 通过 user-api 与 product-api 解析操作者档口范围，失败关闭 |
| `SalesStatisticsInternalController` | 内部销量榜接口（`X-Internal-Token`），供推荐服务拉取 |
| `SalesStatisticsService` | 消费编排：V1/V2/V3/V4 事件分流 + 月售查询 |
| `SalesProjectionService` | MySQL 事务投影：事实表 + 汇总表 + 投影版本递增，重复载荷逐字段一致性校验 |
| `RefundProjectionService` | 退款事实幂等投影：`statistics_refund_events` 只追加，重复 `refund_id` 逐字段比对 |
| `SalesRankingCacheService` | Redis ZSet 榜单：Lua 增量/读取/重建 + Redisson 锁 + fencing generation |
| `SalesStatisticsMessaging` | 3 个 Consumer（销量新旧主题 + 退款完成事件）与显式重抛的错误处理器；收藏榜 Consumer 见 `FavoriteStatisticsMessaging` |
| `SalesPaidEvent` | V1/V2/V3/V4 事件反序列化契约，校验 eventId=`order-paid-sales:{orderId}`；V4 带渠道与行金额 |
| `RefundedEvent` | 退款完成事件（`order-refunded-v1`）反序列化契约，校验 eventId=`order-refunded:{refundId}` |
| `SalesProjectionMapper` | 全部销量投影 SQL |
| `RefundProjectionMapper` | 退款事实插入判重与读取 SQL |
| `AdminSalesReportMapper` | 经营报表按档口、趋势、小时、退款与渠道聚合 SQL |
| `AdminProductRankingMapper` | 菜品销量排行、行金额完整性统计与最新菜名查询 SQL |
| `OrderSalesInternalClient` | V1/V2 兼容：向订单服务回读支付销量快照 |

## 领域模型与数据表

迁移脚本：`docs/database/migrations/statistics_db/V1`（含从订单/支付库的历史迁移与幂等重算汇总）、`V2`（注释修正）、`V3`（补充 `payable_amount` 金额快照并从订单库回填）、`V4`（补充 `channel_code` 与 `line_amount` 并从订单库回填）、`V5`（新建 `statistics_refund_events` 退款事实表）、`V6`（新建 5 张日/月预聚合表与元数据表）、`V7`（周榜 `period_key` 放宽并回填历史 WEEK 汇总）、`V8`（新建收藏榜三张表：`statistics_favorite_states`、`statistics_favorite_events`、`statistics_favorite_backfill_meta`）。人工全量重建预聚合的运维脚本为同目录 `rebuild_preagg.sql`（清空四张维度预聚合表后按完整自然日/月从事实表重算并更新元数据版本）。

### statistics_sales_events（已支付订单销量事实）

| 字段 | 类型 | 约束 | 键 | 说明 |
|---|---|---|---|---|
| event_id | VARCHAR(80) | NOT NULL | 主键 | 稳定销量事件键：`order-paid-sales:{orderId}` |
| order_id | BIGINT UNSIGNED | NOT NULL | uk_statistics_sales_order | 来源订单主键，仅用于幂等去重 |
| window_id | BIGINT UNSIGNED | NOT NULL | 支付时间索引参与 | 下单时所属窗口主键快照 |
| paid_at | DATETIME | NOT NULL | 支付时间索引参与 | 订单首次支付成功时间，按 UTC+8 归属月份 |
| event_version | SMALLINT UNSIGNED | NOT NULL | — | 事件格式版本，供历史兼容与排查 |
| payable_amount | DECIMAL(12,2) | NOT NULL，默认 0 | — | 订单应付金额快照，经营报表销售额口径，退款不冲减 |
| channel_code | VARCHAR(32) | NULL | — | 首次支付渠道快照（V4 事件）；历史 V3 及更早事件为空，渠道分布归入 `UNKNOWN` |
| created_at | DATETIME | NOT NULL，默认当前时间 | — | 统计服务首次持久化事件时间 |

- 唯一键：`uk_statistics_sales_order(order_id)`；普通索引：`idx_statistics_sales_paid_at(paid_at, window_id)`；被明细表外键引用。

### statistics_sales_event_items（订单菜品明细事实）

| 字段 | 类型 | 约束 | 键 | 说明 |
|---|---|---|---|---|
| event_id | VARCHAR(80) | NOT NULL | 联合主键；外键 → events | 所属已支付事件键 |
| item_id | BIGINT UNSIGNED | NOT NULL | 联合主键；商品索引参与 | 订单明细主键快照，识别重复明细及选择最新菜名 |
| product_id | BIGINT UNSIGNED | NOT NULL | 商品索引参与 | 下单时菜品主键快照 |
| product_name | VARCHAR(255) | NOT NULL | — | 下单时菜品名称快照 |
| quantity | INT UNSIGNED | NOT NULL | — | 原始购买份数，退款不会减少销量 |
| line_amount | DECIMAL(12,2) | NULL | — | 明细行应付金额快照（V4 事件）；历史事件为空，排行以 `amountComplete` 标记是否完整 |

- 联合主键 `(event_id, item_id)`；索引 `idx_statistics_sales_item_product(product_id, item_id)`；外键 `fk_statistics_sales_item_event`。

### statistics_refund_events（退款完成事件事实，V5）

| 字段 | 类型 | 约束 | 键 | 说明 |
|---|---|---|---|---|
| refund_id | BIGINT UNSIGNED | NOT NULL | 主键 | 退款单主键，天然幂等键 |
| event_id | VARCHAR(80) | NOT NULL | 唯一键 | 稳定事件键 `order-refunded:{refundId}` |
| order_id | BIGINT UNSIGNED | NOT NULL | 普通索引 | 来源订单主键快照，仅用于排查与对账 |
| window_id | BIGINT UNSIGNED | NOT NULL | 联合索引参与 | 下单时所属窗口主键快照 |
| product_id | BIGINT UNSIGNED | NOT NULL | — | 退款菜品主键快照 |
| product_name | VARCHAR(255) | NOT NULL | — | 退款菜品名称快照 |
| quantity | INT UNSIGNED | NOT NULL | — | 退款份数 |
| amount | DECIMAL(12,2) | NOT NULL | — | 退款金额 |
| refunded_at | DATETIME | NOT NULL | 联合索引参与 | 退款完成时间（退款单置 SUCCESS 的时刻），按此时点归属区间 |
| event_version | SMALLINT UNSIGNED | NOT NULL | — | 事件版本，当前为 1 |
| created_at | DATETIME | NOT NULL，默认当前时间 | — | 统计服务首次持久化时间 |

- 唯一键 `uk_statistics_refund_event(event_id)`；索引 `idx_statistics_refund_refunded_at(refunded_at, window_id)`、`idx_statistics_refund_order(order_id)`；只追加不更新，不存用户 ID、支付单号或退款原因。

### statistics_sales_window_totals（窗口销量汇总）

| 字段 | 类型 | 约束 | 键 | 说明 |
|---|---|---|---|---|
| period_type | VARCHAR(8) | NOT NULL | 联合主键；榜单排序索引参与 | 汇总周期：ALL 累计、MONTH 自然月、WEEK 自然周 |
| period_key | VARCHAR(10) | NOT NULL | 联合主键；榜单排序索引参与 | ALL 固定 ALLTIME，MONTH 为 YYYY-MM，WEEK 为 YYYY-Www（ISO 自然周） |
| window_id | BIGINT UNSIGNED | NOT NULL | 联合主键 | 窗口主键 |
| paid_quantity | BIGINT UNSIGNED | NOT NULL，默认 0 | 榜单排序索引参与 | 已支付订单原始购买总份数，不扣退款 |
| updated_at | DATETIME | NOT NULL，自动更新 | — | 汇总最后变更时间 |

- 联合主键 `(period_type, period_key, window_id)`；索引 `idx_statistics_window_quantity(period_type, period_key, paid_quantity)`。

### statistics_sales_product_totals（菜品销量汇总）

| 字段 | 类型 | 约束 | 键 | 说明 |
|---|---|---|---|---|
| period_type | VARCHAR(8) | NOT NULL | 联合主键；榜单排序索引参与 | 汇总周期：ALL 累计、MONTH 自然月、WEEK 自然周 |
| period_key | VARCHAR(10) | NOT NULL | 联合主键；榜单排序索引参与 | ALL 固定 ALLTIME，MONTH 为 YYYY-MM，WEEK 为 YYYY-Www（ISO 自然周） |
| window_id | BIGINT UNSIGNED | NOT NULL | 联合主键；榜单排序索引参与 | 下单时所属窗口主键 |
| product_id | BIGINT UNSIGNED | NOT NULL | 联合主键；榜单排序索引参与 | 下单时菜品主键 |
| product_name | VARCHAR(255) | NOT NULL | — | 最近一次订单中的菜品名称快照 |
| latest_item_id | BIGINT UNSIGNED | NOT NULL | — | 最近一次名称快照对应的订单明细主键，保证菜名只被更晚明细更新 |
| paid_quantity | BIGINT UNSIGNED | NOT NULL，默认 0 | 榜单排序索引参与 | 已支付订单原始购买总份数，不扣退款 |
| updated_at | DATETIME | NOT NULL，自动更新 | — | 汇总最后变更时间 |

- 联合主键 `(period_type, period_key, window_id, product_id)`；索引 `idx_statistics_product_rank(period_type, period_key, paid_quantity, product_id, window_id)`。

### statistics_sales_projection_meta（投影版本元数据）

| 字段 | 类型 | 约束 | 键 | 说明 |
|---|---|---|---|---|
| projection_id | TINYINT UNSIGNED | NOT NULL | 主键 | 固定单行，当前值 1 |
| version | BIGINT UNSIGNED | NOT NULL，默认 0 | — | MySQL 销量投影每次成功新增订单后递增的版本号，Redis 缓存对账依据 |
| updated_at | DATETIME | NOT NULL，自动更新 | — | 投影版本最后变更时间 |

### 预聚合表（V6，日/月派生读模型）

五张表共享 `period_type`（`DAY` / `MONTH`）与 `period_key`（`YYYY-MM-DD` / `YYYY-MM`）定位周期，主键均为 `(period_type, period_key, window_id[, 维度])`；只物化已经结束的自然日与自然月，当天数据始终走事实表实时聚合。

| 表 | 维度键 | 聚合字段 | 说明 |
|---|---|---|---|
| `statistics_preagg_sales` | `window_id` | `order_count`、`gross_amount`、`paid_quantity`、`refund_amount`、`refund_order_count` | 按窗口的支付/退款汇总；金额与份数分步物化，避免连接翻倍 |
| `statistics_preagg_hourly` | `window_id`、`stat_hour`（0-23） | `order_count`、`gross_amount`、`paid_quantity` | 时段分布数据源 |
| `statistics_preagg_product` | `window_id`、`product_id` | `paid_quantity`、`gross_amount`、`missing_amount_items`、`product_name`、`latest_item_id`、`latest_paid_at` | 菜品排行数据源；行金额缺失明细计数用于 `amountComplete` |
| `statistics_preagg_channel` | `window_id`、`channel_code`（空渠道归 `UNKNOWN`） | `order_count`、`gross_amount`、`paid_quantity` | 渠道分布数据源 |
| `statistics_preagg_meta` | 固定单行 `meta_id=1` | `first_materialized_date`、`last_materialized_date`、`version`、`last_reconciled_at`、`last_diff_count` | 已物化日期边界、版本（重建/修复后递增）与最近对账结果 |

### 收藏榜表（V8）

| 表 | 主键/索引 | 说明 |
|---|---|---|
| `statistics_favorite_states` | 主键 `(product_id, user_hash)`；索引 `(active, product_id)` | 当前收藏状态投影；`active=0` 为取消墓碑；`source_version` 版本条件 upsert |
| `statistics_favorite_events` | 主键 `event_id`；唯一键 `source_version`；索引 `(active, changed_at, product_id)` | 收藏/取消不可变事件事实，月/周新增按 `COUNT(DISTINCT user_hash)` 统计 |
| `statistics_favorite_backfill_meta` | 主键固定单行 `meta_id=1` | `last_event_id`、`snapshot_completed`、`backfill_completed_at` 断点续跑元数据 |

**Redis 键（前缀 `statistics:ranking:{sales:v3}:`）**：`data`（ZSet，成员 `productId:windowId`）、`meta`（Hash，成员含菜名 JSON）、`seen`（订单去重 Set）、`ready`（缓存版本）、`generation`（fencing token）、`lock`（Redisson 键）。三个 Lua 脚本：`apply-sales-v3`（generation 校验、版本必须连续 +1、`seen` 幂等、数量上限 2^53-1、按明细 ID 前缀防菜名回退）、`rebuild-sales-v3`（全量重建）、`read-sales-v3`（版本匹配才返回）。

## 核心业务流程

### 事件消费与 MySQL 投影

1. 消费 `order-paid-sales-v2`（现行，含 V3 与 V4 事件，按 `version` 区分）与 `order-paid-sales-v1`（历史存量）；V1 事件需 Feign 回读订单服务支付销量快照，回读失败抛异常交 MQ 重投。V4 事件自带渠道与行金额，直接使用消息快照。
2. `SalesProjectionService.record` 单事务完成：事件首次插入 → 批量插入明细 → 按 ALL + MONTH 双周期累加窗口/菜品汇总 → 投影版本 +1。
3. 唯一键冲突时逐字段比对重复载荷：完全一致视为幂等成功，不一致抛异常交 MQ（防脏事件覆盖）。旧消息（V3 及更早）不携带渠道/行金额时跳过对应比较，兼容迁移回填后的历史行。
4. 退款链路独立：消费 `order-refunded-v1` → `RefundProjectionService.record` 以 `refund_id` 主键 `INSERT IGNORE`，冲突时逐字段比对（金额数值比较），一致吸收、不一致抛异常重投；不修改销量与销售额事实表。

### Redis 榜单维护

1. 事务提交后抢 Redisson 锁（wait 2s / lease 30s）。
2. 缓存版本 == MySQL 版本-1 且事件为最新时执行增量 Lua；否则锁内全量重建（`DEL` 后从 MySQL 重灌）。
3. fencing generation 自增，Lua 内拒绝旧 generation 写入，防锁过期后旧线程覆盖新缓存。

### 对账（`reconcile`）

默认每 300 秒：抢到锁即按累计汇总与全部事件全量重建缓存，修复死信、Redis 数据丢失等一切漂移。

### 读取

- 累计总榜（`period=ALL`，默认）：Lua 按版本读取 Redis 累计 ZSet；版本不匹配触发锁内重建后再读；重建失败抛「销量榜暂时无法获取，请稍后下拉刷新」，不做降级假数据。
- 月榜（`period=MONTH`）/周榜（`period=WEEK`）：直接读 MySQL `MONTH`/`WEEK` 当期汇总行（周为 ISO 自然周 `YYYY-Www`，周一至周日），数据库即权威、不经 Redis；新事件同事务写入三套周期汇总，历史 WEEK 由 V7 迁移回填。
- 月售：直接读 MONTH 汇总行，数据库即权威，无缓存兜底。

### 收藏榜消费与回填

1. 消费 `user-favorite-changed-v1`（独立消费组 `statistics-favorite-ranking-v1`）：校验事件键 `favorite:{outboxId}`，`WINDOW` 直接确认跳过；`PRODUCT` 事件在同一本地事务写事实表（`INSERT IGNORE` + 冲突逐字段比对）与状态表（SQL 内版本比较 upsert，旧事件与取消墓碑防乱序）。
2. 启动就绪后后台回填：先从 user-service `/internal/users/favorite-events` 分页回放发件箱历史事件并推进 `last_event_id`，再从 `/internal/users/recommendations/favorites` 补齐当前有效收藏快照（`sourceVersion=0` 老收藏只写状态表贡献总榜，不进入月/周新增）；每页独立事务，失败指数退避重试，可中断续跑。
3. 查询：总榜 `COUNT(*) WHERE active=1 GROUP BY product_id`；月/周 `COUNT(DISTINCT user_hash) WHERE active=1 AND changed_at 落在当期区间`；一期不经 Redis，MySQL 即权威。

### 预聚合维护与对账（P3）

`StatisticsPreAggregationJobs` 四类任务均先抢 `ScheduledTaskLock` 租约（`statistics:aggregation:<任务名>`），抢不到直接跳过本轮，异常只记录日志不抛出：

1. **历史回填**：元数据 `last_materialized_date` 为空且事实表有数据时，从最早事实日期回填到昨天（单轮最多 366 天），完成后推进 `first/last_materialized_date` 并递增版本。
2. **按日增量**：从 `last_materialized_date + 1` 物化到昨天（单轮最多 31 天），逐日调用 `StatisticsPreAggregationWriter.materializeDay`，跨过的完整自然月再物化 `materializeMonth`，随后推进元数据边界并失效报表缓存。
3. **近端重建**：每天重算最近 `statistics.aggregation.rebuild-days`（默认 3）天，用于兜底迟到消息、补发事件造成的预聚合偏差；完成后递增版本并失效缓存。
4. **对账**：每小时对最近 `statistics.aggregation.reconcile-days`（默认 7）天逐日比对事实表与预聚合：销售对照事实（订单数、销售额、份数、退款金额），时段与渠道对照销售预聚合（订单数、销售额、份数），菜品对照事实（份数、行金额缺失计数）。有差异时写 `ERROR` 日志（含日期与指标明细），重算差异日及所属完整月，递增版本、失效缓存，并回写 `last_reconciled_at` / `last_diff_count`。

管理端读取路径：`AdminReportSupport` 通过 `StatisticsPreAggregationService.granularity` 判断区间是否被预聚合覆盖（区间为整天零点且落在 `[first_materialized_date, last_materialized_date]` 内；两端均为月初返回 `MONTH`，否则 `DAY`）。覆盖时按粒度读预聚合并放宽区间上限，未覆盖或判断异常时回退事实表实时聚合并沿用原上限；预聚合路径下的区间退款订单数仍回到 `statistics_refund_events` 按订单去重统计。`granularity` 判断为覆盖但读取时元数据已被回退或清空会抛 `IllegalStateException` 直接失败，不伪装成空数据；正常物化只推进元数据边界，该竞态仅可能出现在人工清空元数据等运维操作期间。

### 管理端报表缓存与导出（P3）

- **缓存**：`AdminReportCacheService` 以 Redis 版本号（`statistics:report:cache:version`）拼入键前缀，再对「范围指纹 + 区间 + 粒度 + 对比项等参数」做 SHA-256；`SalesProjectionService.record` 与 `RefundProjectionService.record` 成功写入后在事务提交回调里递增版本，旧版本键自然失效并等待 TTL 过期。读取反序列化失败按未命中处理；Redis 异常时缓存键返回 null，查询直接回源。TTL 由 `statistics.report.cache-ttl-seconds`（默认 60 秒）控制，缓存关闭时所有读取均回源。
- **导出限流**：`AdminReportExportGuard` 按操作者固定窗口计数（`statistics:report:export:rate:{operatorId}`），窗口内超过 `max-per-window`（默认 10 次 / 600 秒）抛 429 `COMMON_429`；关闭限流、Redis 异常或返回空计数时放行。
- **导出审计**：`AdminSalesReportServiceImpl.exportCsv` 无论成功失败均调用 `ManagementAuditLogger.record`，动作 `REPORT_EXPORT`、目标类型 `STATISTICS_REPORT`、目标 ID 为 `from~to`，快照记录区间、粒度、对比项、窗口/食堂参数与成功时的字节数，失败记录错误码后重抛。

## 幂等与并发控制

| 竞争点 | 处理方法 | 失败行为 |
|---|---|---|
| 事件重复消费 | 三层幂等：事件事实表双唯一键（event_id 主键 + order_id 唯一键）+ Lua `seen` Set + 投影版本比对；重复载荷逐字段一致性校验 | 完全一致的重放直接吸收；不一致的脏事件抛异常交 Broker 重投，不覆盖已投影数据 |
| 缓存并发更新（多消费者抢写） | Redisson 锁（wait 2s / lease 30s）内才允许增量或重建；增量 Lua 要求缓存版本严格等于 MySQL 版本-1 且连续 +1 | 版本不满足即放弃增量转全量重建；抢不到锁的对账周期下轮再试 |
| 锁过期后的旧线程写回 | fencing generation：拿锁时自增 generation，Lua 内拒绝旧 generation 写入 | 锁过期后旧线程的写入被 Lua 拒绝，新缓存不被覆盖 |
| 增量与重建竞态 | 重建 `DEL` 后从 MySQL 重灌，在锁内原子完成；读取 Lua 版本不匹配触发锁内重建后再读 | 重建失败返回「销量榜暂时无法获取」，不返回旧版本、不伪造数据 |
| 菜名回退 | Lua 按明细 ID 前缀比较：菜名快照只被更晚的明细更新 | 乱序事件不会把菜名改回旧值 |
| 对账任务与事件处理竞争 | 对账抢到 Redisson 锁才执行全量重建；锁内重建覆盖一切漂移（死信、Redis 数据丢失） | 未抢到锁本轮跳过，下轮再试 |
| 数量溢出 | Lua 先校验上限（2^53-1）再写入 | 达上限的写入被拒绝，避免半成功状态 |
| 预聚合任务多实例并发 | 每类任务先抢 `ScheduledTaskLock` 租约（增量 10 分钟、回填/对账 30 分钟、重建 15 分钟），租约到期自动释放 | 未抢到锁的实例跳过本轮，下一周期再执行；单实例内 `@Scheduled` 串行调度 |
| 预聚合物化中途失败 | 单个自然日/自然月的「先删后插」在同一 `@Transactional` 事务内完成 | 事务回滚保留旧数据，元数据不推进，下轮重试；不会留下半成品预聚合行 |
| 预聚合与实时写入竞态 | 只物化已经结束的自然日/月，当天不物化；迟到事件由近端重建与对账任务修复 | 当天查询始终走事实表；已封账周期的迟到数据最迟在次日重建/对账后修正，对账差异写 ERROR 日志 |
| 报表缓存与写事件竞态 | 缓存键含全局版本号；投影事务提交后 `invalidateAfterCommit` 递增版本；无事务时立即失效 | 旧版本缓存不再被读取，等待 TTL 自然过期；版本递增失败只告警，最多陈旧一个 TTL 周期 |
| 对账修复与读请求并发 | 修复时先重算差异日/完整月，再递增版本并失效缓存 | 修复期间的读请求可能命中旧缓存或旧预聚合，修复完成后版本切换；对账结果只记录日志不阻断查询 |
| 导出并发超限 | Redis 固定窗口原子 INCR + PEXPIRE | 超过阈值返回 429；Redis 不可用时放行并告警，优先保证导出可用 |

## 接口清单

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | `/statistics/rankings/sales?limit=&period=` | JWT + CUSTOMER | `limit` 1-100 默认 50；`period` 默认 `ALL` 读 Redis 累计总榜，`MONTH` 读 MySQL 当前自然月月榜，`WEEK` 读 MySQL 当前 ISO 自然周周榜；其他值返回 400；返回名次、商品、窗口、销量与更新时间 |
| GET | `/statistics/windows/monthly-sales` | JWT + CUSTOMER | 当前自然月全窗口总份数 |
| GET | `/statistics/windows/{windowId}/monthly-sales` | JWT + CUSTOMER | 单窗口月总售 + 菜品月售 |
| GET | `/statistics/admin/sales-report` | JWT + 管理三业务角色 | 完整经营报表：标量、档口明细、食堂汇总、趋势与对比基期，含 `refundAmount`/`refundOrderCount`/`netAmount`；区间上限按 `bucket` 分级 |
| GET | `/statistics/admin/overview` | JWT + 管理三业务角色 | 首页轻量概览：标量、趋势、头部档口与环比标量；`compare` 仅支持 `PREVIOUS`，`topLimit` 1-20 默认 8 |
| GET | `/statistics/admin/sales-report/export` | JWT + 管理三业务角色 | 经营报表 CSV（UTF-8 BOM，含汇总/档口明细/趋势三段，汇总与档口明细含退款金额/净额），参数同 `sales-report`；按操作者限制频次（默认 600 秒 10 次，超限 429），成功失败均记录 `REPORT_EXPORT` 审计 |
| GET | `/statistics/admin/product-ranking` | JWT + 管理三业务角色 | 菜品销量排行：`sort=quantity`（默认，按份数）或 `amount`（按明细行金额合计），`limit` 1-100 默认 20，区间上限 366 天；返回 `grossAmount` 与 `amountComplete` |
| GET | `/statistics/admin/hourly-distribution` | JWT + 管理三业务角色 | 0-23 小时与早餐/午餐/晚餐/其他时段分布，区间上限 366 天 |
| GET | `/statistics/admin/channel-distribution` | JWT + 管理三业务角色 | 支付渠道分布：各渠道订单数、销售额、份数、销售额占比（两位小数），无渠道归 `UNKNOWN`，区间上限 366 天 |
| GET | `/statistics/rankings/favorites` | JWT + CUSTOMER | 学生端菜品收藏榜：`period=ALL|MONTH|WEEK`（默认 ALL），`limit` 1-100 默认 50；总榜为当前净收藏人数，月/周为当期新增收藏去重人数 |
| GET | `/internal/statistics/rankings/sales` | X-Internal-Token | 供推荐服务读取累计总榜（固定 `ALL`），网关不路由 |

管理端端点共同约定：`from`/`to` 为 ISO 日期时间左闭右开；`windowId` 必须落在操作者范围内，
`restaurantId` 通过档口归属收窄范围且映射不可用时失败关闭（503）；范围解析失败一律拒绝，
不退化成全平台。数据范围来自 `StatisticsScopeResolver`，角色由
`@PreAuthorize("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER','GENERAL_MANAGER')")` 限制，
`SYSTEM_ADMIN` 不自动获得经营数据访问权。

区间上限（P3 起按是否被预聚合覆盖分级）：未覆盖或预聚合异常时沿用实时上限（固定区间 366 天；趋势 `HOUR` 7 天、`DAY` 92 天、`WEEK` 366 天、`MONTH` 1096 天、`YEAR` 3650 天）；区间为整天零点且落在预聚合已物化范围内时放宽为固定区间 1096 天、趋势 `HOUR` 31 天、`DAY` 366 天、`WEEK` 1096 天、`MONTH` 3650 天、`YEAR` 7300 天。对比基期区间单独校验覆盖与上限，基期未覆盖且超出实时上限时返回 400。口径细节见 `docs/services/statistics/STATISTICS_CALIBER.md`。

## 消息、异步与缓存设计

| binding | topic | 消费组 | 生产方 |
|---|---|---|---|
| salesStatisticsPaid-in-0 | `order-paid-sales-v2` | `statistics-sales-v2` | 订单服务 Outbox（同步发送），含 V3/V4 事件 |
| legacySalesStatisticsPaid-in-0 | `order-paid-sales-v1` | `statistics-sales-v1` | 历史 topic，仅消费存量 |
| statisticsRefund-in-0 | `order-refunded-v1` | `statistics-refund-v1` | 订单服务退款 Outbox（同步发送），退款完成事件 V1 |
| favoriteStatisticsChanged-in-0 | `user-favorite-changed-v1` | `statistics-favorite-ranking-v1` | 用户服务收藏发件箱，收藏/取消墓碑事件；独立消费组，不影响推荐服务 |

- 幂等链：eventId + 数据库双唯一键 + Lua `seen` Set + 投影版本比对。
- 错误处理：任何 MySQL/Redis 故障抛异常不确认消息，RocketMQ 重投 16 次后进死信；对账任务兜底。
- 本服务不生产消息。

## 安全设计

无状态 JWT + RSA 验签 + jti 黑名单；学生角色限定查询接口；内部接口共享令牌；`/internal/**` 无网关路由。

## 配置项清单

| 配置 | 默认 | 说明 |
|---|---|---|
| `statistics.sales.reconcile-delay-ms` | 300000 | 榜单对账间隔 |
| `statistics.favorite.hash-secret` | `dev-only-favorite-ranking-hash-secret-2026`（仅本地开发） | 收藏榜 HMAC-SHA256 密钥，生产必须通过 `STATISTICS_FAVORITE_HASH_SECRET` 注入且固定不变 |
| `statistics.favorite.backfill.enabled` | true | 启动后台回填开关 |
| `statistics.favorite.backfill.page-size` | 200 | 发件箱导出每页条数（1-500） |
| `statistics.favorite.backfill.snapshot-page-size` | 100 | 当前有效收藏快照每页条数（1-100） |
| `statistics.favorite.backfill.retry-base-ms` / `retry-max-ms` | 5000 / 300000 | 回填失败指数退避基础与上限（毫秒） |
| `statistics.messaging.enabled` | true | 消息消费开关 |
| `statistics.aggregation.enabled` | true | 预聚合定时任务总开关（`matchIfMissing=true`） |
| `statistics.aggregation.initial-delay-ms` / `incremental-delay-ms` | 60000 / 600000 | 按日增量任务首次延迟与间隔 |
| `statistics.aggregation.backfill-initial-delay-ms` / `backfill-delay-ms` | 30000 / 21600000 | 历史回填任务首次延迟与间隔 |
| `statistics.aggregation.rebuild-initial-delay-ms` / `rebuild-delay-ms` | 300000 / 86400000 | 近端重建任务首次延迟与间隔 |
| `statistics.aggregation.reconcile-initial-delay-ms` / `reconcile-delay-ms` | 600000 / 3600000 | 对账任务首次延迟与间隔 |
| `statistics.aggregation.rebuild-days` | 3 | 近端重建覆盖的最近天数 |
| `statistics.aggregation.reconcile-days` | 7 | 对账覆盖的最近天数 |
| `statistics.report.cache.enabled` | true | 管理端报表短时缓存开关 |
| `statistics.report.cache-ttl-seconds` | 60 | 报表缓存 TTL（秒） |
| `statistics.report.export.enabled` | true | 导出频次限制开关 |
| `statistics.report.export.max-per-window` | 10 | 单操作者窗口内最大导出次数 |
| `statistics.report.export.window-seconds` | 600 | 导出限流窗口长度（秒） |
| `internal.scope.token` | — | 服务间共享令牌 |
| `ROCKETMQ_NAMESERVER` | 127.0.0.1:9876 | MQ 地址 |

## 异常与失败行为

- 缓存版本落后超过 1 或抢锁失败：直接全量重建或返回服务不可用，绝不返回旧版本榜单。
- 重建一次把全部事件 ID 传入 Lua，事件规模极大后需改影子 Key 分批（代码注释已标注）。
- 数量上限 2^53-1（`MAX_EXACT_REDIS_INTEGER`），Lua 先校验上限再写入，避免半成功。

## 关键代码入口

`SalesRankingCacheService`（缓存版本对账、Lua 与 fencing 设计）→ `SalesProjectionService`（MySQL 投影与幂等）→ `apply-sales-v3.lua` / `rebuild-sales-v3.lua`（原子性细节）。

## 口径与执行约定

- 支付时间为空或历史记录无法关联支付单时不得伪造时间（不允许用订单更新时间或当前时间猜测，避免落入错误月份），该事件按失败处理交重试。
- 数据保留边界：事实表只存订单 ID、窗口 ID、支付时间与菜品快照，不复制用户身份、支付凭证或退款敏感信息。
- 并发口径：订单支付与取消并发时仅状态条件更新胜者写支付时间与事件，重复通知不覆盖时间、不重复写事件。
- 数据库账号最小授权：仅授予本库读写权限。
- 迁移执行：迁移前备份订单库与支付库并校验可读；脚本固定 utf8mb4 客户端字符集后幂等重跑（首次执行曾因字符集导致中文状态条件未命中）。
- 学生端月售刷新规则：从其他页面返回首页时只静默重读月售汇总（不重载窗口目录、不重置筛选、不重播动画）；已有成功数据时请求失败保留旧值，首次失败显示占位符，不把未知数据显示成零。

## 已知限制与未验证项

- 销量口径固定为「已支付份数，退款不冲减」，与商品销量榜展示一致；不提供退款后销量修正。
- 退款与净额口径：销售额按首次支付时间归属，退款按退款完成时间（`refunded_at`）归属，`netAmount = grossAmount − refundAmount`；跨期退款可能让净额为负，属于现金口径的正常现象，不回溯冲减原支付区间。
- 行金额完整性：历史 V3 及更早事件与无法回填的旧行 `line_amount` 为空，按销售额排序时仅累计已有金额，并以 `amountComplete=false` 提示数据不完整。
- 榜单缓存重建的规模化方案（影子 Key 分批）尚未实施。
- 预聚合只物化已结束的自然日/自然月，当天数据与超出 `[first_materialized_date, last_materialized_date]` 的区间走事实表实时聚合；首次部署需等待回填任务完成或人工执行 `rebuild_preagg.sql` 后才能享受放宽后的区间上限。
- 预聚合表是派生数据，迁移脚本 `V6` 未创建外键与级联清理，人工重建请使用 `rebuild_preagg.sql`（整表清空后重算并更新元数据版本）。
- 报表缓存为短时缓存（默认 TTL 60 秒）：投影提交后通过版本递增立即失效；定时重建、对账修复、人工重建也会递增版本并失效缓存，但若版本递增失败仅告警，最坏情况多陈旧一个 TTL 周期。
- 导出限流为单操作者固定窗口计数（默认 10 次 / 600 秒），Redis 不可用时放行；导出审计只记录参数快照与字节数，不保存导出文件内容。
- 收藏榜（V8，2026-12-30）：迁移已在开发库执行并核验注释编码与幂等，后端仅 javac 静态编译，前端脚本测试通过；RocketMQ 消费、回填与页面展示运行期联调尚未执行。
- 运行联调与对账任务的实际修复效果未验证；P2 与 P3 后端代码及迁移脚本（含 `statistics_db/V6`、`rebuild_preagg.sql`）尚未运行 Maven 与开发库迁移验证。

## 关联文档

- `docs/services/statistics/STATISTICS_CALIBER.md`：统计口径文档（字段定义、时间归属、退款口径、餐次划分、权限与范围、预聚合与缓存约定）。
- `docs/services/statistics/FAVORITE_RANKING.md`：学生端菜品收藏榜口径、表结构、消费与回填说明。
- `docs/plans/statistics/ADMIN_STATISTICS_EXPANSION_PLAN.md`：管理端统计扩展计划（P1–P3）。
- `docs/database/migrations/statistics_db/`：建表、历史数据迁移与预聚合重建脚本。
- `recommendation-service/README.md`：热榜消费方。
- 根 README「跨模块业务链路」：支付 → 销量 → 榜单链路。
