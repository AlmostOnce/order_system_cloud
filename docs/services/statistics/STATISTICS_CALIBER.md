# 管理端统计口径说明（P3）

> 适用范围：`statistics-service` 面向管理端的经营报表、概览、菜品排行、时段分布、渠道分布与 CSV 导出。
> 对应实现：`AdminReportSupport`、`AdminSalesReportServiceImpl`、`AdminProductRankingServiceImpl`、
> `AdminHourlyDistributionServiceImpl`、`AdminChannelDistributionServiceImpl`、`AdminReportCsvWriter`。
> 口径调整必须同步更新本文档与对应单元测试。

---

## 1. 事实来源

统计服务只读取 `statistics_db` 中由消息投影写入的三张事实表，不跨库查询订单库、支付库或商品库：

| 事实表 | 写入方 | 内容 |
|---|---|---|
| `statistics_sales_events` | 支付成功事件消费（`SalesProjectionService.record`） | 订单级已支付事实：订单 ID、档口 ID、首次支付时间、应付金额、支付渠道快照 |
| `statistics_sales_event_items` | 同上（与事件头同事务） | 订单菜品明细快照：明细 ID、菜品 ID、菜名、份数、明细行金额 |
| `statistics_refund_events` | 退款完成事件消费（`RefundProjectionService.record`） | 退款完成事实：退款单 ID、订单 ID、档口 ID、菜品、份数、退款金额、退款完成时间 |

事实表只追加不物理删除，不保存用户身份、支付凭证或退款原因。管理端所有接口只返回聚合值。

---

## 2. 字段定义

### 2.1 经营报表（`/statistics/admin/sales-report`、`/overview`、`/sales-report/export`）

| 字段 | 定义 | 计算口径 |
|---|---|---|
| `orderCount` | 已支付订单数 | 区间内 `statistics_sales_events` 的事件数，按首次支付时间归属 |
| `grossAmount` | 销售额（流水） | 区间内 `payable_amount` 合计，退款不冲减 |
| `averageOrderAmount` | 客单价 | `grossAmount ÷ orderCount`，保留两位小数、四舍五入；无订单时为 `0.00` |
| `paidQuantity` | 份数 | 区间内事件关联明细的 `quantity` 合计，退款不冲减 |
| `refundAmount` | 退款金额 | 区间内 `statistics_refund_events.amount` 合计，按退款完成时间归属 |
| `refundOrderCount` | 退款订单数 | 区间内发生退款的订单数，按 `order_id` 去重（整个区间去重，不按周期累加） |
| `netAmount` | 净额 | `grossAmount − refundAmount`，保留两位小数；跨期退款可为负 |
| `windows[]` | 档口明细 | 按 `window_id` 分组，按销售额降序、同额按档口 ID 升序；含 `refundAmount` 与 `netAmount` |
| `restaurants[]` | 食堂汇总 | 由档口明细按档口→食堂归属在服务端归组；`restaurantId=null` 表示未归属食堂，排在最后 |
| `trend[]` | 趋势点 | 按 `bucket` 粒度聚合的 `orderCount`、`grossAmount`、`paidQuantity`，按时间升序 |
| `comparisons[]` | 对比基期 | `PREVIOUS`（等长上一周期）/`YEAR`（去年同期），字段结构与主报表一致 |

### 2.2 菜品排行（`/statistics/admin/product-ranking`）

| 字段 | 定义 |
|---|---|
| `paidQuantity` | 区间内 `(window_id, product_id)` 的明细份数合计，退款不冲减 |
| `grossAmount` | 区间内明细行 `line_amount` 合计；历史缺失行金额的明细不计入 |
| `amountComplete` | 区间内不存在 `line_amount IS NULL` 的明细时为 `true`；否则为 `false`，提示按销售额口径不完整 |
| `productName` | 区间内最近一笔支付明细的菜名快照（按 `paid_at DESC, item_id DESC` 取第一条） |
| `sort` | `quantity`（默认，按份数降序）或 `amount`（按行金额合计降序）；同值按 `productId ASC, windowId ASC` 稳定排序 |

### 2.3 时段分布（`/statistics/admin/hourly-distribution`）

| 字段 | 定义 |
|---|---|
| `hours[]` | 固定 0–23 共 24 项，无成交小时补零；每项含 `orderCount`、`grossAmount`、`paidQuantity` |
| `mealPeriods[]` | 固定四个餐次：`BREAKFAST`（早餐）、`LUNCH`（午餐）、`DINNER`（晚餐）、`OTHER`（其他时段），由小时结果在内存累加 |

### 2.4 支付渠道分布（`/statistics/admin/channel-distribution`）

| 字段 | 定义 |
|---|---|
| `channelCode` | 支付渠道快照去空白后的编码；空值或空白统一归入 `UNKNOWN` |
| `orderCount` / `grossAmount` / `paidQuantity` | 该渠道的已支付订单数、应付金额合计、份数合计 |
| `share` | 该渠道销售额占区间总销售额的百分比，保留两位小数；总销售额 ≤ 0 时为 `0.00` |

---

## 3. 时间归属

- **支付口径**：以订单首次支付成功时间 `paid_at` 归属区间，左闭右开 `[from, to)`；退款不冲减历史销售额与份数。
- **退款口径**：以退款完成时间 `refunded_at` 归属区间；与支付口径相互独立，区间内没有支付流水时也会如实返回退款金额与负净额。
- **业务时区**：统一按东八区 `Asia/Shanghai` 解释自然日、自然月与小时；数据库连接初始化固定 `SET SESSION time_zone = '+08:00'`，物化任务与重建脚本同样固定 `+08:00`。
- **区间校验**：`from`、`to` 必填 ISO 日期时间；`to` 必须晚于 `from`，否则返回 400。
- **趋势时间键**（`bucket` 白名单，客户端不能自定义格式）：

  | `bucket` | 时间键示例 | 说明 |
  |---|---|---|
  | `HOUR` | `2026-11-30 09` | 按小时，小时取 `HOUR(paid_at)` |
  | `DAY` | `2026-11-30` | 自然日 |
  | `WEEK` | `2026-W49` | ISO 周（`%x-W%v`） |
  | `MONTH` | `2026-11` | 自然月 |
  | `YEAR` | `2026` | 自然年 |

---

## 4. 退款口径

- 采用**现金口径**：`净额 = 区间销售额 − 区间退款金额`，不回溯冲减原支付所在区间的销售额，也不减少份数与销量。
- 跨期退款（原支付在上期、退款在本期）会使本期净额低于销售额甚至为负，属于口径正常现象，不视为数据错误。
- 退款订单数按**整个请求区间**对 `order_id` 去重；预聚合表按周期存储的 `refund_order_count` 只在周期内去重，跨周期区间由报表服务回到退款事实表重新统计，不直接累加预聚合列。
- 退款金额按 `statistics_refund_events` 逐笔事实汇总，同一退款单重复消息由 `refund_id` 主键幂等吸收，不会重复累计。

---

## 5. 餐次划分

| 餐次编码 | 中文名 | 小时区间（含左不含右） |
|---|---|---|
| `BREAKFAST` | 早餐 | `[05:00, 10:00)` |
| `LUNCH` | 午餐 | `[10:00, 14:00)` |
| `DINNER` | 晚餐 | `[16:00, 21:00)` |
| `OTHER` | 其他时段 | 其余小时（0–4、14–15、21–23） |

- 划分依据为支付时间所在小时（业务时区），实现集中在 `AdminHourlyDistributionServiceImpl.MEAL_PERIODS` 与 `mealPeriodIndex`。
- 餐次汇总由同一份小时结果累加，保证「小时合计 = 餐次合计 = 报表汇总」。
- 调整餐次边界时只改上述常量与 `mealPeriodIndex`，并同步更新本文档与 `AdminHourlyDistributionMealPeriodTest`。

---

## 6. 菜品排行与行金额完整性

- 排行只返回 `(window_id, product_id)` 聚合，不返回订单明细。
- `sort=amount` 使用明细行应付金额 `line_amount`（与订单行小计一致，含折扣后金额）；历史 V3 及更早事件缺少 `line_amount` 时，这些明细不计入金额合计，并以 `amountComplete=false` 明确提示，不能把缺失当 0 当作完整销售额。
- 菜名只在排行命中后按组合补全，避免为展示名称扫描全区间明细；商品服务名称不可用时 `windowName` 为 `null`，前端按编号兜底，不影响数值。

---

## 7. 权限与数据范围

- **角色**：管理端统计端点统一使用 `@PreAuthorize("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER','GENERAL_MANAGER')")`；`SYSTEM_ADMIN` 不自动获得经营数据访问权（待确认项，未放宽）。
- **数据范围**：由 `StatisticsScopeResolver` 解析操作者授权档口，再应用 `windowId` 与 `restaurantId` 收窄：
  - 平台范围：`queryWindowIds = null`，表示不限档口；
  - 餐厅范围：展开为下属档口；
  - 档口范围：只统计直接授权档口；
  - `windowId` 不在授权范围内或非法：返回 404，不区分“无权限”与“不存在”；
  - `restaurantId`：通过档口→食堂映射收窄，映射不可用时返回 503（失败关闭），食堂无范围内档口返回 404。
- **失败关闭**：范围解析或食堂映射依赖故障时返回 503，绝不退化成全平台或空数据。
- **名称补全降级**：档口名、食堂名属于展示字段，远程失败只记录日志并返回 `null`，不影响金额、订单数与份数。
- **导出**：与查询同角色、同范围、同参数；导出动作额外写管理审计（见 §10）。

---

## 8. 区间上限与预聚合

### 8.1 实时明细上限（默认）

| 端点 | 上限 |
|---|---|
| `sales-report` / `overview` / `export`（按 `bucket`） | `HOUR` 7 天、`DAY` 92 天、`WEEK` 366 天、`MONTH` 1096 天、`YEAR` 3650 天 |
| `product-ranking` / `hourly-distribution` / `channel-distribution` | 固定 366 天 |

### 8.2 预聚合放宽上限

当请求区间同时满足以下条件时，报表服务读取预聚合表并按放宽上限校验：

1. `from`、`to` 都是自然日零点；
2. `statistics_preagg_meta` 存在且 `first_materialized_date`、`last_materialized_date` 非空；
3. `[from 日期, to 日期)` 完全落在 `[first_materialized_date, last_materialized_date + 1 天)` 内。

放宽后的上限：

| 端点 | 放宽上限 |
|---|---|
| `sales-report` / `overview` / `export`（按 `bucket`） | `HOUR` 31 天、`DAY` 366 天、`WEEK` 1096 天、`MONTH` 3650 天、`YEAR` 7300 天 |
| `product-ranking` / `hourly-distribution` / `channel-distribution` | 固定 1096 天 |

- 未覆盖（含当天、非零点区间、元数据为空、历史回填未完成）时回退实时明细聚合，并沿用 §8.1 的严格上限。
- 覆盖判断异常按未覆盖处理，保证元数据故障不会放行长区间明细扫描。
- 预聚合路径与实时明细路径返回结构、排序与口径完全一致。
- `compare=PREVIOUS/YEAR` 的对比基期区间单独做覆盖判断与上限校验：若主区间因预聚合覆盖而放宽、但平移后的基期早于已物化范围且超出实时上限，整个请求返回 400（需缩短区间或去掉对比），不会为基期扫描超长实时明细。

---

## 9. 预聚合表、物化任务与对账

### 9.1 预聚合表（`statistics_db`，迁移 `V6`）

| 表 | 维度 | 说明 |
|---|---|---|
| `statistics_preagg_sales` | `(period_type, period_key, window_id)` | 支付订单数/金额/份数与退款金额/退款订单数 |
| `statistics_preagg_hourly` | `(period_type, period_key, window_id, stat_hour)` | 时段维度订单数/金额/份数 |
| `statistics_preagg_product` | `(period_type, period_key, window_id, product_id)` | 菜品份数/行金额/缺失条数/最新菜名 |
| `statistics_preagg_channel` | `(period_type, period_key, window_id, channel_code)` | 渠道订单数/金额/份数（空渠道归 `UNKNOWN`） |
| `statistics_preagg_meta` | 固定单行 `meta_id=1` | 物化起止日期、版本、最近对账时间与差异数 |

- `period_type = DAY` 时 `period_key` 为 `YYYY-MM-DD`，只物化已结束的自然日（业务时区昨天及以前）。
- `period_type = MONTH` 时 `period_key` 为 `YYYY-MM`，只在该自然月全部日期物化完成后重算。
- 查询时若区间起止都是某月 1 日零点则读取 MONTH 行，否则读取 DAY 行；趋势固定读取 DAY 行（`HOUR` 读取日时段表），保证跨月趋势点精确到天。

### 9.2 定时任务（`StatisticsPreAggregationJobs`）

| 任务 | 默认触发 | 行为 |
|---|---|---|
| 历史回填 `backfill` | 启动 30 秒后，之后每 6 小时 | 元数据未建立时从事实最早日期起分批物化已结束日期（每轮最多 366 天），追上昨天后交由增量任务 |
| 按日增量 `incremental` | 启动 60 秒后，之后每 10 分钟 | 从已物化最晚日期次日逐日物化到昨天（每轮最多 31 天），成功后推进元数据并递增版本 |
| 近端重建 `rebuildRecent` | 启动 5 分钟后，之后每天 | 重算最近 3 天及所属完整月份，吸收迟到事实与人工修复 |
| 事实对账 `reconcile` | 启动 10 分钟后，之后每小时 | 对比最近 7 天事实与预聚合按日汇总；差异记告警日志、自动重算差异日期与完整月份并递增版本 |

- 全部任务通过 `ScheduledTaskLock` 做多实例互斥，抢不到租约的实例跳过本轮。
- 单日物化在独立事务内先删后写，重复执行幂等；失败回滚且不推进元数据，下一轮从失败日期重试。
- 全量重建脚本：`docs/database/migrations/statistics_db/rebuild_preagg.sql`（只物化已结束日期，事务内清空重算并回写元数据）。

### 9.3 对账指标

- 销售预聚合对照事实：`orderCount`、`grossAmount`、`paidQuantity`、`refundAmount`。
- 时段/渠道预聚合对照销售预聚合：`orderCount`、`grossAmount`、`paidQuantity`（销售已与事实对齐，三者应一致）。
- 菜品预聚合对照事实：`paidQuantity`、`missingAmountItems`；菜品 `grossAmount` 为明细行金额口径，与订单应付金额口径不同，不做相等比较。

---

## 10. 查询缓存、导出审计与频次限制

### 10.1 报表短时缓存

- 缓存对象：`sales-report`、`overview`、`product-ranking`、`hourly-distribution`、`channel-distribution` 的响应 VO。
- 键：`statistics:report:cache:{version}:{namespace}:{sha256(命名空间|范围指纹|参数...)}`；范围指纹包含指定档口、参与聚合的档口集合（排序）与档口→食堂映射（排序），不同操作者范围不共用缓存。
- TTL：默认 60 秒（`statistics.report.cache-ttl-seconds`），缓存开关 `statistics.report.cache.enabled`。
- 失效：支付销量投影、退款投影在本地事务提交后递增版本（`afterCommit`）；预聚合任务物化/重建/修复后递增版本。版本递增失败只记告警，由短 TTL 兜底。
- 降级：Redis 异常、版本读取失败、反序列化失败一律按未命中处理并回源数据库，不因缓存故障让报表失败。

### 10.2 导出审计

- 导出动作记为 `REPORT_EXPORT`，目标类型 `STATISTICS_REPORT`，目标 ID 为 `from~to`；变更后快照记录区间、粒度、对比口径、档口/食堂参数与导出字节数。
- 成功与失败（参数错误、越权、频次超限、内部错误）都记录，失败带业务错误码；由 `ManagementAuditLogger` 写入审计日志并投递审计服务。

### 10.3 导出频次限制

- 按操作者内部用户 ID 在 Redis 做固定窗口计数：默认 10 分钟内最多 10 次（`statistics.report.export.max-per-window`、`statistics.report.export.window-seconds`），开关 `statistics.report.export.enabled`。
- 超限返回 429（`COMMON_429`，提示「导出过于频繁，请稍后再试」），不执行聚合与 CSV 生成。
- Redis 不可用或计数结果无法确认时放行并记录告警；频次限制属于防滥用保护，不作为权限边界。

---

## 11. 维护约定

- 口径变化必须同时更新：实现类、本文档、相关单元测试与 `docs/architecture/api/API_DOCS.md`。
- 修改餐次边界改 `AdminHourlyDistributionServiceImpl.MEAL_PERIODS` 与 `mealPeriodIndex`；修改渠道归并改 `AdminChannelDistributionServiceImpl.normalizeChannel` 与预聚合物化 SQL（两处必须一致）。
- 修改趋势粒度白名单改 `AdminReportSupport.BUCKET_PATTERNS` 与上限映射；新增粒度需同步预聚合查询与 `AdminReportSupport` 放宽上限。
- 预聚合表结构变化须新增迁移脚本（不删列、不修改事实表），并同步 `StatisticsPreAggregationMapper` 与 `rebuild_preagg.sql`。
