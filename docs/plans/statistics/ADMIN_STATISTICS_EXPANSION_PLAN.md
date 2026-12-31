# 管理端统计能力扩展方案（P1–P3）

> 文档性质：**实施方案（未实施）**。本文只做现状核对与分阶段设计，不修改业务代码、不新增迁移、不运行 Maven、不构建管理端。
> 编写日期：2026-12-29。
> 基线代码：`statistics-service`（管理端仅 `GET /statistics/admin/sales-report`）、`order-service`（销量 outbox 与退款）、`payment-service`（支付渠道与退款执行）、`comment-service` / `coupon-service` / `stock-service`（各域事实）、管理端 `E:/oreder_sys_cloud_admin`（`StatsView.vue` 流水统计、`ReportsView.vue` 经营报表、`HomeView.vue` 运营概览）。
> **验证边界**：所有现状判断来自源码与迁移脚本静态核对；未连接开发库、未启动任何服务、未调用真实接口。本文新增的接口、表结构、事件均为待实施设计。

---

## 1. 结论摘要

1. **现状确实单一**：统计服务面向管理端只有 1 个端点、1 套「已支付流水」口径；学生端有 3 个查询端点和 1 个内部端点。底层事实只有订单级金额与菜品份数，没有退款、渠道、明细金额等字段。
2. **扩展按数据就绪度分三步**：
   - **P1（数据已具备，风险低）**：管理端菜品销量排行、趋势补份数、服务端食堂维度汇总与名称、轻量概览端点、报表 CSV 导出、餐次/时段分布。
   - **P2（需扩事件或新增消费）**：退款事件与退款/净收入口径；销量事件升级 V4 携带明细金额与支付渠道，支持菜品销售额与渠道分布；评价、优惠券、库存、订单状态等跨域指标由各自服务提供管理端汇总接口，不并入统计服务。
   - **P3（架构治理）**：按日/月预聚合表、定时任务与缓存、统计口径文档、审计与导出频次控制。
3. **口径边界不变**：学生端销量榜与月售仍为「已支付原始份数，退款不冲减」，本次不改；管理端新增的退款金额、净收入是**并行展示的新口径**，在响应字段和页面文案里明确标注，不回写、不冲减历史销量事实。
4. **职责边界**：`statistics-service` 继续做**交易与销量口径**（流水、订单数、份数、菜品销量、退款、时段、渠道）的唯一所有者；评价、优惠券、库存、账号等属于各业务域，由各域服务提供管理端汇总接口，管理端聚合展示，避免统计服务演变成跨域大泥球。
5. **兼容性**：P1 全部为新增端点或**追加字段**，现有 `sales-report` 请求与响应结构保持向后兼容；P2 事件版本向前兼容 V1/V2/V3，迁移脚本可重跑、只增列不删列。

---

## 2. 现状核对（源码事实）

### 2.1 统计服务现有端点

| 端点 | 权限 | 说明 | 位置 |
|---|---|---|---|
| `GET /statistics/rankings/sales?limit=` | `CUSTOMER` | 全站累计菜品销量榜（ALL，无时间范围、无数据范围） | `SalesStatisticsController` |
| `GET /statistics/windows/monthly-sales` | `CUSTOMER` | 当前自然月全部窗口总份数 | 同上 |
| `GET /statistics/windows/{windowId}/monthly-sales` | `CUSTOMER` | 单窗口月总售与菜品月售 | 同上 |
| `GET /internal/statistics/rankings/sales` | `X-Internal-Token` | 供推荐服务读取，网关不路由 | `SalesStatisticsInternalController` |
| `GET /statistics/admin/sales-report` | `STALL_MANAGER` / `RESTAURANT_MANAGER` / `GENERAL_MANAGER` | 唯一的管理端经营报表端点 | `AdminSalesReportController` |

`sales-report` 参数：`from`、`to`（必填，ISO 日期时间，左闭右开）、`windowId`、`restaurantId`、`bucket`（`HOUR/DAY/WEEK/MONTH/YEAR`，默认 `DAY`）、`compare`（`PREVIOUS/YEAR/BOTH`）。
返回 `AdminSalesReportVO`：`orderCount`、`grossAmount`、`averageOrderAmount`、`paidQuantity`、`windows[]`（`windowId/restaurantId/windowName/orderCount/grossAmount/paidQuantity`）、`trend[]`（`period/grossAmount/orderCount`）、`comparisons[]`（同构基期）。

### 2.2 统计库事实

| 表 | 关键字段 | 说明 |
|---|---|---|
| `statistics_sales_events` | `event_id`、`order_id`、`window_id`、`paid_at`、`event_version`、`payable_amount` | 订单级已支付事实；无用户 ID、无渠道、无状态 |
| `statistics_sales_event_items` | `event_id`、`item_id`、`product_id`、`product_name`、`quantity` | 菜品份数快照；**没有明细金额** |
| `statistics_sales_window_totals` | `period_type`、`period_key`、`window_id`、`paid_quantity` | ALL/MONTH/WEEK 份数汇总，供学生总榜、月榜、周榜与月售（WEEK 由 V7 新增） |
| `statistics_sales_product_totals` | 同上 + `product_id`、`product_name`、`latest_item_id` | 同上 |
| `statistics_sales_projection_meta` | `projection_id`、`version` | Redis 榜单版本对账 |

迁移脚本最新为 `docs/database/migrations/statistics_db/V3__add_sales_event_amount.sql`，下一版本从 `V4` 起。

### 2.3 管理端消费现状

| 页面 | 使用的接口 | 前端自行计算的部分 |
|---|---|---|
| `pages/stats/StatsView.vue` 流水统计 | `fetchSalesReport`（`api/order-admin.ts`） | 食堂卡片按 `windows[].restaurantId` 用 `groupByRestaurant` 归组；流水构成、档口排行均由前端按窗口行聚合；日均、趋势补点也由前端计算 |
| `pages/reports/ReportsView.vue` 经营报表 | `fetchSalesReport` | 仅做区间筛选与表格展示 |
| `pages/home/HomeView.vue` 运营概览 | `fetchSalesReport` 两次（今日带 `compare=PREVIOUS`，近 7 日带 `bucket=DAY`） | 今日指标卡、近 7 日折线、档口销售分布环图都从 `windows`/`trend` 取数 |

### 2.4 缺口清单（按域）

| 域 | 缺口 | 数据所在 / 阻塞点 |
|---|---|---|
| 菜品 | 无管理端菜品销量排行、无菜品销售额 | `event_items` 有份数，可直接做销量排行；明细金额缺失，`order_db.order_items` 有 `unit_price_snapshot`、`line_amount` 但未进事件 |
| 退款 | 无退款金额、退款率、净收入、取消率 | 统计服务只消费支付成功事件；`order_db.order_refunds` 有 `refund_id/order_id/product_id/quantity/amount/status/updated_at`，无退款事件或 outbox |
| 支付渠道 | 无渠道占比、支付成功率 | `payment_db.payments.channel_code/status/paid_amount`；订单支付回调（`OrderInternalController#markOrderPaid`）目前只传 `paidAt`，不带渠道 |
| 时段/餐次 | 趋势无份数；无小时分布与餐次汇总 | `paid_at` 可算小时与餐次；份数需关联 `event_items`，当前趋势查询只查事件头 |
| 食堂维度 | 服务端不返回食堂聚合与食堂名称 | `WindowInternalClient` 只有 `getWindowNames`、`getWindowRestaurantIds`、单条 `getRestaurant`，没有批量餐厅名称接口 |
| 评价 | 无按范围/区间的评分趋势、差评率 | `comment-service` 仅单菜品/单窗口全量 `ReviewSummaryVO`（`reviewCount/averageScore/positiveCount/negativeCount/imageCount`） |
| 优惠券 | 无领取、核销、优惠金额统计 | `coupon_db` 有 `coupon_template`、`user_coupon`、`coupon_use_record`，无统计接口 |
| 库存 | 无售罄率、缺货统计 | `stock_db` 有 `stock`、`stock_flow`，无统计接口 |
| 用户/复购 | 无新客、复购、客群 | 统计事件**有意不存 user_id**（隐私边界），不能直接算 |
| 性能 | 所有报表实时扫事件与明细；`compare=BOTH` 时同一区间被扫三次；无缓存、无导出、无预聚合 | `AdminSalesReportServiceImpl.aggregate()` 每个基期独立执行；区间上限随 `bucket` 分级（HOUR 7 天、DAY 92 天、WEEK 366 天、MONTH 1096 天、YEAR 3650 天）本质是在限制扫描量 |

---

## 3. 目标与非目标

### 3.1 目标

1. 管理端在不新增事件消费的前提下，先拿到「菜品销量、食堂汇总、时段/餐次、导出、轻量概览」五类经营数据（P1）。
2. 在扩展事件契约后，拿到「退款/净收入、菜品销售额、支付渠道分布」三类交易深化数据（P2），并与现有流水口径对账一致。
3. 明确跨域指标（评价、优惠券、库存、订单状态、账号）的归属服务与接口形态，管理端统一聚合展示，而不是全部塞进统计服务（P2 配套 / P3）。
4. 通过预聚合、缓存与口径文档，把报表从「实时扫明细」升级为「预聚合为主、明细兜底」（P3）。

### 3.2 非目标

- 不改学生端任何接口、榜单口径与页面；退款仍不冲减学生端销量。
- 不引入新的统计中间件（如 ClickHouse、Doris），继续使用 `statistics_db` + Redis。
- 不做实时大屏、不做自助式即席分析（Text-to-SQL）、不做财务级对账（净额只到「区间流水 − 区间退款」的业务口径）。
- 不把用户身份、订单号、支付流水等明细暴露给管理端报表接口；所有返回仍为聚合值。
- 不改变现有 `sales-report` 的权限角色集合（`SYSTEM_ADMIN` 是否可看经营数据列入待确认项）。

---

## 4. 总体路线图

| 阶段 | 内容 | 数据依赖 | 主要风险 | 交付物 |
|---|---|---|---|---|
| **P1** | 1) 菜品销量排行；2) 趋势补 `paidQuantity`；3) 服务端食堂维度汇总与名称；4) 轻量概览端点；5) CSV 导出；6) 餐次/时段分布 | 仅现有 `statistics_sales_events` / `statistics_sales_event_items` | 查询扫描量、与 `sales-report` 口径一致性、响应字段兼容 | 新端点 + 字段追加 + 管理端页面改造 + 契约/单元测试 |
| **P2** | 1) 退款事件与退款/净收入口径；2) 销量事件 V4（明细 `lineAmount` + 支付渠道）与菜品销售额、渠道分布；3) 跨域指标归属与接口建议 | `order_db`、`payment_db` 扩列/扩事件；新增 outbox 与统计表 | 事件版本兼容、历史回填、跨期退款口径、MQ 顺序 | `order_db`/`statistics_db` 迁移 + 消费者 + 报表扩展 + 管理端列/图 |
| **P3** | 1) 日/月预聚合表与定时任务；2) 查询缓存；3) 统计口径文档；4) 导出审计/频次；5) 跨域指标落地 | 前两阶段数据 | 预聚合与实时事实的一致性、重建任务幂等 | 预聚合表 + 任务 + 对账脚本 + 文档 |

---

## 5. P1 详细设计（数据已具备）

### 5.1 管理端菜品销量排行

**端点**：`GET /statistics/admin/product-ranking`

| 参数 | 必填 | 说明 |
|---|---|---|
| `from` / `to` | 是 | ISO 日期时间，左闭右开，口径与 `sales-report` 相同（首次支付时间落入区间） |
| `windowId` | 否 | 单档口；必须落在操作者范围内 |
| `restaurantId` | 否 | 食堂；通过档口归属收窄范围，映射不可用时失败关闭（503） |
| `limit` | 否 | 默认 20，范围 1–100 |

**区间上限**：本端点没有 `bucket`，统一限制跨度 ≤ 366 天，超出返回 400（`报表区间不能超过 366 天`）；P3 预聚合后放宽。

**返回** `AdminProductRankingVO`：

```json
{
  "from": "2026-12-01T00:00:00",
  "to": "2026-12-29T00:00:00",
  "windowId": null,
  "items": [
    { "productId": 12, "productName": "番茄炒蛋", "windowId": 3, "windowName": "一食堂·家常菜", "paidQuantity": 186 }
  ]
}
```

- 口径：只统计已支付原始份数，退款不冲减，与学生端一致。
- 排序：`paidQuantity DESC, productId ASC, windowId ASC`，保证同份数结果稳定。
- 菜名：同一 `(window_id, product_id)` 取区间内**最近一笔支付明细**的 `product_name` 快照，避免旧名覆盖新名。SQL 用窗口函数 `ROW_NUMBER() OVER (PARTITION BY e.window_id, i.product_id ORDER BY e.paid_at DESC, i.item_id DESC)` 取最新名称，再与份数聚合结果关联；MySQL 8 支持，需确认开发库版本（当前迁移使用生成列与 `information_schema`，按 MySQL 8 设计）。
- 档口名称批量补全复用 `loadWindowNames`，失败时 `windowName` 为 `null`，前端回落显示编号。
- 范围解析复用 `StatisticsScopeResolver`；把 `AdminSalesReportServiceImpl` 中「档口参数校验 + 食堂过滤 + 范围解析」抽成包内共享组件（如 `AdminReportScopeSupport`），避免新端点复制一套范围逻辑导致口径漂移。
- 空范围：直接返回 `items: []`，不执行聚合 SQL。

**SQL 草案**（金额查询与份数查询继续分开，避免事件头与明细连接后订单数/金额翻倍）：

```sql
SELECT e.window_id AS windowId,
       i.product_id AS productId,
       SUM(i.quantity) AS paidQuantity
FROM statistics_sales_events e
JOIN statistics_sales_event_items i ON i.event_id = e.event_id
WHERE e.paid_at >= #{from} AND e.paid_at < #{to}
  AND e.window_id IN (...)
GROUP BY e.window_id, i.product_id
ORDER BY paidQuantity DESC, productId ASC, windowId ASC
LIMIT #{limit}
```

### 5.2 趋势点补 `paidQuantity`

- `SalesTrendPointVO` 由 `record(period, grossAmount, orderCount)` 扩展为 `record(period, grossAmount, orderCount, paidQuantity)`。
- 新增 `AdminSalesReportMapper.selectQuantityTrend(from, to, windowIds, pattern)`，单独从 `events JOIN items` 按 `DATE_FORMAT(e.paid_at, #{pattern})` 聚合份数；服务层 `loadTrend` 按 `period` 合并到金额趋势行，缺失份数补 0。
- 不能把份数直接并进现有 `selectSalesTrend` 的 `SUM`：连接明细会让 `COUNT(*)` 与 `SUM(payable_amount)` 按明细行翻倍。
- 兼容性：JSON 只新增字段；管理端 `SalesTrendPoint` 类型加 `paidQuantity?: number`（兼容旧响应），趋势提示可展示份数。
- 对比基期的 `trend` 同步获得份数，结构保持一致。

### 5.3 服务端食堂维度汇总与名称

- `AdminSalesReportVO` 与 `AdminSalesComparisonVO` 追加 `restaurants` 字段（放在 `windows` 之前或之后均可，Jackson 按名称序列化，前端不受字段顺序影响）：

```json
{
  "restaurants": [
    {
      "restaurantId": 1,
      "restaurantName": "一食堂",
      "orderCount": 320,
      "grossAmount": 5820.50,
      "averageOrderAmount": 18.19,
      "paidQuantity": 690
    }
  ]
}
```

- 聚合来源：对已查出的 `windows` 明细按 `restaurantId` 归组，金额/订单数/份数求和，客单价按「金额 ÷ 订单数」保留两位小数；`restaurantId == null` 的档口归入 `restaurantId: null` 分组，前端显示「未归属食堂」。
- 名称补全：`product-api` 的 `WindowInternalClient` 新增批量接口 `GET /internal/restaurants/names?restaurantIds=`，`product-service` 实现对应内部端点（仅返回主键到名称映射，`X-Internal-Token` 校验）；统计服务批量调用并缓存本次请求内的映射。名称属于展示字段，失败只记日志并返回 `null`，不影响金额与份数。
- 兼容性：`windows` 字段保留，`StatsView.vue` 可逐步从 `groupByRestaurant` 切换到服务端 `restaurants`；切换前旧字段仍可用。

### 5.4 轻量概览端点

**端点**：`GET /statistics/admin/overview`

供管理端首页使用，避免为两张指标卡拉整套 `sales-report`（含全量 `windows` 与完整对比基期明细）。

| 参数 | 必填 | 说明 |
|---|---|---|
| `from` / `to` | 是 | 左闭右开，区间校验同 `sales-report` |
| `bucket` | 否 | 默认 `DAY`，范围校验同 `sales-report` |
| `windowId` / `restaurantId` | 否 | 范围规则同 `sales-report` |
| `compare` | 否 | 仅支持 `PREVIOUS`（首页今日卡只需要环比），其他值返回 400 |
| `topLimit` | 否 | 返回销售额最高的档口数，默认 8，范围 1–20 |

**返回** `AdminOverviewVO`：

```json
{
  "from": "2026-12-29T00:00:00",
  "to": "2026-12-30T00:00:00",
  "windowId": null,
  "orderCount": 128,
  "grossAmount": 2314.50,
  "averageOrderAmount": 18.08,
  "paidQuantity": 276,
  "trend": [ { "period": "2026-12-29 11", "grossAmount": 520.00, "orderCount": 28, "paidQuantity": 61 } ],
  "topWindows": [ { "windowId": 3, "windowName": "一食堂·家常菜", "grossAmount": 860.00 } ],
  "comparison": {
    "label": "PREVIOUS",
    "from": "2026-12-28T00:00:00",
    "to": "2026-12-29T00:00:00",
    "orderCount": 120,
    "grossAmount": 2100.00,
    "averageOrderAmount": 17.50,
    "paidQuantity": 260
  }
}
```

- 与 `sales-report` 复用同一套聚合与范围解析；对比基期只返回标量，不返回 `windows`/`trend`，减少一次全量明细查询与响应体积。
- 管理端 `HomeView.vue` 今日与近 7 日两次调用改走 `/overview`；`ReportsView`、`StatsView` 继续使用 `/sales-report`。
- 空范围返回零值 + 空趋势，不返回 `null`。

### 5.5 报表导出 CSV

**端点**：`GET /statistics/admin/sales-report/export`

- 参数与 `sales-report` 一致（`from/to` 必填，`windowId/restaurantId/bucket/compare` 可选）。
- 权限与范围校验完全复用 `sales-report`；不提供任何订单号、用户、支付凭证字段。
- 响应：`Content-Type: text/csv; charset=UTF-8`，`Content-Disposition: attachment; filename="sales-report-{yyyyMMdd-HHmm}-{yyyyMMdd-HHmm}.csv"`，内容以 UTF-8 BOM（`EF BB BF`）开头，保证 Excel 直接打开中文不乱码。
- 内容结构：
  1. 汇总区：区间、订单数、销售额、客单价、份数；请求了 `compare` 时追加各基期汇总行。
  2. 明细区：档口 ID、档口名称、食堂 ID、食堂名称、订单数、销售额、份数、客单价（按销售额降序）。
  3. 可选：趋势区（period、订单数、销售额、份数）。
- 安全：单元格以 `= + - @` 开头时前置单引号，防 CSV 公式注入（档口名、食堂名来自数据库）；导出响应由服务端一次性生成 `byte[]`（档口数量有界，不流式分页），并记录一次应用日志用于排查。
- 管理端下载需携带 JWT：`api/order-admin.ts` 用 `fetch` 带 `Authorization` 取 `Blob`，再 `URL.createObjectURL` 触发下载，不能用 `window.open`（不会带令牌）。

### 5.6 餐次与时段分布

**端点**：`GET /statistics/admin/hourly-distribution`

| 参数 | 必填 | 说明 |
|---|---|---|
| `from` / `to` | 是 | 左闭右开；跨度 ≤ 366 天 |
| `windowId` / `restaurantId` | 否 | 范围规则同 `sales-report` |

**返回**：

```json
{
  "from": "2026-12-01T00:00:00",
  "to": "2026-12-29T00:00:00",
  "hours": [
    { "hour": 0, "orderCount": 0, "grossAmount": 0.00, "paidQuantity": 0 }
  ],
  "mealPeriods": [
    { "code": "BREAKFAST", "label": "早餐", "orderCount": 120, "grossAmount": 1800.00, "paidQuantity": 260 },
    { "code": "LUNCH", "label": "午餐", "orderCount": 420, "grossAmount": 8200.00, "paidQuantity": 910 },
    { "code": "DINNER", "label": "晚餐", "orderCount": 360, "grossAmount": 6900.00, "paidQuantity": 780 },
    { "code": "OTHER", "label": "其他时段", "orderCount": 80, "grossAmount": 1200.00, "paidQuantity": 160 }
  ]
}
```

- 口径：按 `paid_at` 的小时归属（`HOUR(e.paid_at)`，会话时区 `+08:00`）；`hours` 固定返回 24 项（无数据补 0），方便前端直接画柱状图。
- 餐次定义（可配置常量，写入口径文档）：早餐 `[05:00, 10:00)`、午餐 `[10:00, 14:00)`、晚餐 `[16:00, 21:00)`、其余为 `OTHER`。该划分需业务确认，列入待确认项。
- 金额与份数分别聚合再按小时合并，避免连接翻倍；实现上与 5.2 共用「按小时份数」查询思路。

### 5.7 P1 验收与对账

对同一 `from/to/windowId/restaurantId`：

1. `product-ranking` 的 `SUM(paidQuantity)`（全量，非截断 limit 时）应等于 `sales-report` 的 `paidQuantity`。
2. `overview` 的四个标量、`trend` 合计、`topWindows` 之外的档口金额之和（若返回全量）应与 `sales-report` 一致；本端点只返回 top N，校验时用同参数调用 `sales-report` 对比标量与趋势合计。
3. `sales-report.restaurants` 的金额/订单数/份数合计应等于 `windows` 明细合计，也等于顶层汇总。
4. `hourly-distribution` 的 24 小时合计、四个餐次合计均应等于 `sales-report` 的对应汇总。
5. 导出 CSV 的明细行数与 `windows` 行数一致，汇总区数值与顶层汇总一致。

---

## 6. P2 详细设计（需扩事件或新增消费）

### 6.1 退款事件与退款/净收入口径

**现状**：退款业务事实在 `order_db.order_refunds`，`status` 取值 `PENDING/REJECTED/APPEALED/APPROVED/PROCESSING/SUCCESS/CLOSED`；`OrderRefundServiceImpl` 在资金与必要库存步骤均确认后才把状态置为 `SUCCESS`（本地事务）。统计服务目前完全不感知退款。

**事件生产（order-service）**：

- 新增 `order_refund_outbox` 表（`order_db` V18 迁移），字段：`event_id`（PK，`order-refunded:{refundId}`）、`refund_id`（唯一键）、`payload`、`status`、`attempts`、`next_attempt_at`、`created_at`、`published_at`，与现有 `order-paid-sales` outbox 同构。
- 在 `OrderRefundServiceImpl` 将退款置为 `SUCCESS` 的**同一本地事务**写入 outbox，复用现有 outbox 发布器模式：同步发送等待 Broker 确认，失败保留记录退避重试。
- 主题：`order-refunded-v1`，消费组 `statistics-refund-v1`；事件体：

```json
{
  "version": 1,
  "eventId": "order-refunded:901",
  "refundId": 901,
  "orderId": 10086,
  "windowId": 3,
  "productId": 12,
  "productName": "番茄炒蛋",
  "quantity": 1,
  "amount": 12.00,
  "refundedAt": "2026-12-28T12:30:00"
}
```

- 不含 `user_id`、支付单号、退款原因；`windowId` 取订单快照（事件生产时从 `orders.window_id` 读取，与销量事件同源）。

**统计侧消费与存储（statistics-service）**：

- 迁移 `statistics_db` V5 新建 `statistics_refund_events`：

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `refund_id` | BIGINT UNSIGNED | 主键 | 退款主键，天然幂等键 |
| `event_id` | VARCHAR(80) | 唯一键 | 事件键 `order-refunded:{refundId}` |
| `order_id` | BIGINT UNSIGNED | 普通索引 | 来源订单，仅用于排查与对账 |
| `window_id` | BIGINT UNSIGNED | 联合索引 | 下单时窗口快照 |
| `product_id` | BIGINT UNSIGNED | 索引 | 菜品主键 |
| `product_name` | VARCHAR(255) | NOT NULL | 退款时菜名快照 |
| `quantity` | INT UNSIGNED | NOT NULL | 退款份数 |
| `amount` | DECIMAL(12,2) | NOT NULL | 退款金额 |
| `refunded_at` | DATETIME | 联合索引 | 退款完成时间（`SUCCESS` 时刻） |
| `event_version` | SMALLINT UNSIGNED | NOT NULL | 事件版本 |
| `created_at` | DATETIME | 默认当前时间 | 首次持久化时间 |

- 消费逻辑：先按 `refund_id` 插入，唯一键冲突时逐字段比对（一致视为幂等重放，不一致抛异常交 Broker 重投，避免脏事件覆盖）；失败重试 16 次后进死信，由后续对账任务兜底。
- **报表口径**：新增字段按**退款完成时间**落入区间，与支付口径并行展示：
  - `refundAmount`：区间内完成退款的金额合计；
  - `refundOrderCount`：区间内发生退款的订单数（按 `order_id` 去重）；
  - `netAmount = grossAmount - refundAmount`（区间流水 − 区间退款，业务口径，不做跨期追溯调整）；
  - `windows[]` 追加 `refundAmount`，可选 `netAmount`。
- 管理端文案需明确：「销售额按首次支付时间统计，退款不冲减；净额 = 区间流水 − 区间退款」。跨期退款可能让某日 `netAmount` 明显低于 `grossAmount` 甚至为负（例如退上月订单），这是现金口径的正常现象，不视为数据错误；若业务要求「冲减原支付区间」，需要按 `order_id` 回溯原事件，属于另一套口径，列入待确认项。
- 学生端与推荐服务完全不受影响：它们仍读销量汇总表与 Redis，不读退款表。

### 6.2 销量事件 V4：明细金额与支付渠道

**目标**：让统计服务能独立输出「菜品销售额」与「支付渠道分布」，不跨库查询订单/支付库。

**事件契约（order-service `OrderPaidSalesEvent` V4）**：

```json
{
  "version": 4,
  "eventId": "order-paid-sales:10086",
  "orderId": 10086,
  "paidAt": "2026-12-28T12:05:00",
  "windowId": 3,
  "payableAmount": 36.00,
  "channelCode": "WECHAT",
  "items": [
    { "itemId": 5001, "productId": 12, "productName": "番茄炒蛋", "quantity": 2, "lineAmount": 24.00 }
  ]
}
```

- 明细金额取 `order_db.order_items.line_amount`（下单时固化的行小计）；渠道取订单支付成功时落库的渠道快照（见下）。
- 版本兼容：V1/V2/V3 仍可消费；V4 事件与 V3 共用 `order-paid-sales-v2` 主题，通过 `version` 字段区分；`SalesPaidEvent.valid()` 增加 `version == 4` 分支，要求 `channelCode` 非空、每条明细 `lineAmount` 非空且 ≥ 0。
- 消费侧 `statistics_sales_event_items` 增加 `line_amount DECIMAL(12,2) NULL`；`statistics_sales_events` 增加 `channel_code VARCHAR(32) NULL`。历史 V3 及更早事件从订单库回填（见 6.4 迁移）；无法回填的旧行保持 `NULL`。
- 报表接口对 `lineAmount` 缺失保持诚实：`AdminProductRankingVO` 增加 `grossAmount` 与 `amountComplete: boolean`（范围内存在任一 `line_amount IS NULL` 的明细时为 `false`），前端在该情况下标注「部分历史订单无明细金额」，不用 0 冒充完整数据。

**支付渠道的来源**：

- `payment_db.payments` 已有 `channel_code`；当前支付成功回调到订单内部接口 `PATCH /orders/internal/{orderId}/paid` 只传 `paidAt`。
- 方案：`orders` 表增加 `pay_channel VARCHAR(32) NULL` 快照列（`order_db` V18）；支付服务回调时一并传入 `channelCode`（`OrderInternalController#markOrderPaid` 请求体加字段，允许为空兼容旧调用）；订单首次支付 CAS 成功时写入，后续不改写；销量 outbox V4 从订单行读取。
- 历史回填：用 `payment_db.payments` 中 `status='SUCCESS'` 的记录按 `order_id` 回填 `orders.pay_channel`，再回填 `statistics_sales_events.channel_code`。

**报表扩展**：

- `sales-report` 的 `windows[]` 追加 `grossAmount` 已有、无需改；新增渠道维度端点 `GET /statistics/admin/channel-distribution?from&to&windowId&restaurantId`，返回各渠道的 `orderCount`、`grossAmount`、`paidQuantity`、`share`（按销售额占比，服务端保留两位小数），无渠道记录归入 `UNKNOWN`。
- `product-ranking` 增加 `sort=quantity|amount`（默认 `quantity`），`amount` 排序时返回 `grossAmount`；排序稳定性：`grossAmount DESC, paidQuantity DESC, productId ASC, windowId ASC`。

**支付成功率**：`payments` 的 `CREATED/FAILED/CLOSED/SUCCESS` 属于支付服务过程指标，且未支付订单在统计库没有销量事件，无法按档口范围收敛。建议由 `payment-service` 提供平台级管理端汇总接口（`/payments/admin/channel-summary?from&to`），仅 `GENERAL_MANAGER`/`SYSTEM_ADMIN` 可见；若受限角色也要看，需要订单服务把 `windowId` 提供给支付事件，成本较高，列入待确认项。

### 6.3 跨域指标归属（不并入统计服务）

以下指标由各自业务域提供服务，管理端统一在「经营分析」或各自页面展示；统计服务不新增对这些库的依赖。

| 域 | 建议接口（归属服务） | 返回要点 | 说明 |
|---|---|---|---|
| 评价 | `GET /comments/admin/review-summary?windowId&restaurantId&from&to`（comment-service） | `reviewCount`、`averageScore`、`positiveCount`、`negativeCount`、`imageCount`、按日趋势 | 现有 `ReviewSummaryVO` 是单菜品/单窗口全量口径，需新增带时间与范围的管理端聚合；数据范围校验需复用该服务已有的管理端范围逻辑 |
| 优惠券 | `GET /coupons/admin/stats?from&to&windowId`（coupon-service） | 领取量、核销量、核销率、优惠金额 | 基于 `user_coupon`、`coupon_use_record`；按模板/档口维度 |
| 库存 | `GET /stocks/admin/summary?windowId&from&to`（stock-service） | 售罄菜品数、缺货次数、售罄时长占比 | 基于 `stock` 当前值与 `stock_flow` 流水；「售罄时长」需要流水区间推导，先给售罄菜品数与缺货次数 |
| 订单状态 | `GET /orders/admin/status-summary?from&to&windowId`（order-service） | 各状态订单数、取消率、退款申请待处理数/平均处理时长 | 基于 `orders` 状态与 `order_refunds`；与统计服务支付口径互补，不混用 |
| 账号/新客 | 现有 `/users/admin/**` 账号汇总（user-service） | 现有 `SYSTEM_ADMIN` 账号指标 | 新客/复购需要跨订单与账号，且统计事件有意不存用户 ID，列为 P3 待评估，不在本期实现 |

> 收藏偏好（学生端收藏榜）属于学生端独立需求，已另行设计与实施，见 `docs/plans/statistics/FAVORITE_RANKING_PLAN.md` 与 `docs/services/statistics/FAVORITE_RANKING.md`；本期不提供管理端收藏报表，不改变本节跨域指标归属边界。

### 6.4 P2 迁移与回填清单

| 库 | 脚本 | 内容 | 幂等与回填 |
|---|---|---|---|
| `order_db` | `V18__add_pay_channel_and_refund_outbox.sql` | `orders` 加 `pay_channel`；新建 `order_refund_outbox`；索引 | 首条可执行语句 `SET NAMES utf8mb4;`；列存在性检查后再 `ALTER`；`pay_channel` 从 `payment_db.payments` 成功记录回填；outbox 表 `CREATE TABLE IF NOT EXISTS` |
| `statistics_db` | `V4__add_admin_analytics_fields.sql` | `statistics_sales_events` 加 `channel_code`；`statistics_sales_event_items` 加 `line_amount` | 从 `order_db.orders.pay_channel`、`order_db.order_items.line_amount` 按 `order_id`/`item_id` 回填；只更新不一致或为空的行 |
| `statistics_db` | `V5__create_refund_events.sql` | 新建 `statistics_refund_events` | `CREATE TABLE IF NOT EXISTS`；含中文注释与最小权限账号授权检查 |
| `product_db` | 无表变更 | 仅新增内部接口 `/internal/restaurants/names` | 接口层改动，无迁移 |

所有脚本遵循现有约定：UTF-8 无 BOM、`SET NAMES utf8mb4;` 位于任何 `CREATE/ALTER/USE` 之前、执行后按 `HEX(column_comment)` 核验中文注释、不删除列、不物理删除业务数据。

---

## 7. 权限、数据范围与安全

- **角色**：新增的管理端统计端点统一使用 `@PreAuthorize("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER','GENERAL_MANAGER')")`，与现有 `sales-report` 一致；`SYSTEM_ADMIN` 不自动获得经营数据访问权（是否开放列入待确认项）。
- **数据范围**：所有端点必须复用 `StatisticsScopeResolver`（fail closed：用户服务/商品服务不可用返回 503，绝不退化成全平台）；`windowId` 必须落在范围内；`restaurantId` 过滤依赖档口→食堂映射，映射不可用返回 503。抽共享范围校验组件，避免各端点各写一套。
- **网关**：现有路由 `Path=/api/statistics,/api/statistics/**` 已覆盖新增端点，无需新增网关配置；`/internal/**` 不路由，仅服务间 `X-Internal-Token` 访问。
- **导出**：与查询同权限同范围；响应只含聚合值；文件名固定前缀，不拼接客户端原始参数；CSV 公式注入转义；导出失败返回标准 JSON 错误而非半截文件。
- **隐私**：不返回订单号、用户 ID、支付单号、退款原因；退款事件与统计表不存 `user_id`；跨域指标同样只返回聚合值。
- **审计**：P1/P2 沿用现有服务访问日志；P3 可对导出动作补一条审计事件（谁、什么区间、什么范围），便于追责。

---

## 8. 管理端改造

| 文件 | 改动 | 阶段 |
|---|---|---|
| `src/api/order-admin.ts` | 新增 `fetchProductRanking`、`fetchHourlyDistribution`、`fetchAdminOverview`、导出下载函数（带 JWT 取 Blob）；`SalesTrendPoint` 加 `paidQuantity?: number`；`SalesReport` 加 `restaurants?: SalesRestaurantRow[]`、`refundAmount?`、`netAmount?` 等可选字段，兼容旧后端 | P1 / P2 |
| `src/pages/stats/StatsView.vue` | 新增「菜品排行」面板（Top N，P1 按份数，P2 可切销售额）；食堂卡片优先使用服务端 `restaurants`，缺省回退现有 `groupByRestaurant`；趋势提示展示份数；增加「导出」按钮；新增「时段分布」面板（24 小时柱状图 + 四个餐次汇总） | P1 / P2 |
| `src/pages/reports/ReportsView.vue` | 明细表加「退款金额/净额」列（P2）；增加「导出」按钮；空状态与口径说明按现有 `ops-inline-note` 风格 | P1 / P2 |
| `src/pages/home/HomeView.vue` | 今日与近 7 日改调 `/statistics/admin/overview`，减少传输与前端计算；指标卡与环图字段从 `overview` 取 | P1 |
| `src/api/__tests__/order-admin.test.ts` | 补充新接口的查询串拼接与响应解析用例（沿用现有 vitest 风格） | P1 / P2 |

前端约束：继续遵守 `AGENTS.md` 的圆角/毛玻璃/动效令牌约定与「页面文案克制」要求，口径说明只写在图例或 tooltip 里，不放长段解释；所有金额、占比由服务端返回或仅做展示换算，不在前端重算聚合。

---

## 9. 测试与验收

### 9.1 后端

- **契约测试**（沿用 `AdminSalesReportContractTest` 的反射断言风格，不启动 Spring 容器）：新增端点的方法存在性、`@PreAuthorize` 角色表达式、参数名与 `@RequestParam` 必填性、`DateTimeFormat.ISO.DATE_TIME`。
- **单元测试**：范围与区间校验（各端点跨度上限、`from >= to`、`windowId` 越界、`restaurantId` 映射缺失）、趋势合并（缺失份数补 0、不重复累计）、食堂归组（`restaurantId=null` 分组、客单价两位小数）、CSV 生成（BOM、转义、行数）、退款幂等（重复 `refund_id` 一致吸收、不一致拒绝）。
- **静态核对**：新增 SQL 的参数绑定只使用 `#{}`，`pattern` 只来自白名单；Mapper 注解 SQL 不拼接客户端值；所有新增/修改代码配套中文注释（类、方法、关键步骤、事务/幂等/重试/边界说明）。
- **按项目约定不运行 Maven**；测试源码完成后如实标注「未执行」。

### 9.2 管理端

- `npm run type-check`、`npm run test`（现有 vitest）、`npm run build`；在 P1/P2 完成后各执行一次并记录结果。
- 手工验收：日/周/月/季/年五个周期切换、食堂下钻、导出文件 Excel 打开中文正常、菜品排行 Top N 与流水汇总对账一致。

### 9.3 迁移与联调

- 开发库迁移按约定在脚本核对无误后执行并核验（本文阶段不执行）：列/表存在性、回填行数、`HEX(column_comment)` 中文注释、重复执行无额外写入。
- 联调需启动服务与 MQ：验证 V3/V4 混合消息消费、退款事件消费与死信重试、旧版管理端在新增字段下的兼容性（新增字段缺省不报错）。

---

## 10. 风险、兼容与回滚

| 风险 | 影响 | 应对 |
|---|---|---|
| 实时聚合扫描量增长 | 长区间/平台范围查询变慢 | P1 端点设跨度上限（366 天）；P3 引入日/月预聚合表与缓存；保留明细兜底 |
| 菜品排行与报表份数不一致 | 口径漂移 | 共用同一套范围解析与事实表；验收时做合计对账（§5.7） |
| V4 历史明细金额缺失 | 菜品销售额不完整 | 回填 + `amountComplete` 标志，前端明确提示；不把缺失当 0 |
| 退款跨期导致净额波动/为负 | 业务误读 | 响应字段与页面文案明确「区间流水 − 区间退款」；不冲减历史销售额；待确认是否要追溯口径 |
| 退款事件与支付事件顺序 | 报表短时缺退款或缺少销量 | 退款事实独立按 `window_id` 存储与聚合，不依赖销量事件先到；对账任务兜底 |
| 范围解析依赖用户/商品服务 | 依赖故障时报表不可用 | 保持 fail closed，返回 503 而不是展示越权或空数据 |
| 新增字段破坏旧前端 | 旧版管理端解析失败 | 所有响应只追加可选字段；管理端类型用可选属性；先发后端再发前端 |
| CSV 公式注入 | 打开文件触发公式 | 前置单引号转义 `= + - @` 开头的单元格 |
| 迁移中断 | 半成品结构 | 列存在性检查、`IF NOT EXISTS`、只更新不一致行，支持重跑 |

**回滚**：P1 全部为新增端点/追加字段，回滚只需回退代码，无数据迁移；P2 新增列可保留（`NULL` 不影响旧代码），停用新消费者与 V4 发布即可回到 V3 链路，outbox 表与退款事实表保留不影响现有功能。

---

## 11. 待确认项（需业务/用户拍板）

1. **退款口径**：按「退款完成时间」归属区间并展示「流水 / 退款 / 净额」（本文推荐），还是按原支付区间冲减？
2. **菜品销售额口径**：直接用 `order_items.line_amount`（与订单行小计一致，含折扣后金额），还是按原价 `unit_price_snapshot × quantity`？
3. **餐次时间划分**：早餐 `[05,10)`、午餐 `[10,14)`、晚餐 `[16,21)` 是否符合食堂实际营业时段？
4. **角色范围**：`SYSTEM_ADMIN` 是否需要查看平台经营数据？支付成功率是否只对 `GENERAL_MANAGER`/`SYSTEM_ADMIN` 开放？
5. **导出范围**：导出是否包含趋势与对比基期？是否需要限制导出频率或记录审计？
   （P3 已按默认实现：导出包含汇总/档口明细/趋势三段；按操作者限制默认 600 秒 10 次，超限 429；成功失败均记录 `REPORT_EXPORT` 审计；阈值可通过配置调整，是否收紧待业务确认。）
6. **跨域指标页面**：评价、优惠券、库存、订单状态是集中到管理端「经营分析」新页面，还是留在各自现有页面？
7. **用户维度**：是否需要新客/复购指标？若需要，需另行设计「不落 user_id 的聚合事件」或由订单服务提供管理端聚合接口，不能在统计事件里直接加用户标识。

---

## 12. 任务清单

### P1（数据已具备）

- [x] `statistics-service`：抽取共享范围校验组件；新增 `AdminProductRankingController/Service/Mapper/VO`（`/statistics/admin/product-ranking`）。
- [x] `statistics-service`：`SalesTrendPointVO` 补 `paidQuantity`，新增按粒度份数查询并合并。
- [x] `product-service` + `product-api`：新增 `/internal/restaurants/names` 批量名称接口与客户端方法。
- [x] `statistics-service`：`AdminSalesReportVO` / `AdminSalesComparisonVO` 追加 `restaurants`，完成食堂归组与名称补全。
- [x] `statistics-service`：新增 `/statistics/admin/overview`（轻量概览）。
- [x] `statistics-service`：新增 `/statistics/admin/sales-report/export`（CSV，BOM、转义）。
- [x] `statistics-service`：新增 `/statistics/admin/hourly-distribution`（24 小时 + 餐次）。
- [x] `statistics-service`：契约测试与单元测试（未运行 Maven，如实记录）。
- [x] 管理端：`api/order-admin.ts` 新接口；`StatsView` 菜品排行/食堂字段/份数提示/导出/时段分布面板；`ReportsView` 导出；`HomeView` 改走 `/overview`；`order-admin.test.ts` 用例；`type-check`/`test`/`build`（2026-12-29 全部通过：22 个测试文件 115 个用例）。
- [x] 文档：更新 `statistics-service/README.md`、`docs/services/statistics/SALES_RANKING.md` 端点表、`docs/architecture/api/API_DOCS.md`、`product-service/README.md`。

> 2026-12-29 执行说明：后端按项目约定未运行 Maven，静态核对通过；管理端 `npm run type-check`、`npm run test`、`npm run build` 均通过。`hourly-distribution` 已在 `StatsView.vue` 增加时段分布面板（24 小时柱状图 + 早餐/午餐/晚餐/其他时段四个餐次汇总），与报表、菜品排行并行取数、失败独立提示。

### P2（扩事件与消费）

- [x] `order-service`：`order_db` V18（`orders.pay_channel`、`order_refund_outbox`）；支付回调接口接收 `channelCode` 并写订单快照；退款 `SUCCESS` 同事务写 outbox 与发布器；销量事件 V4（明细 `lineAmount` + `channelCode`）。
- [x] `payment-service`：回调/查询链路把 `channel_code` 传给订单内部接口（`OrderPaidCommand.channelCode`）；渠道成功率管理端汇总接口仍为待确认项，未实现。
- [x] `statistics-service`：`statistics_db` V4/V5 迁移与回填；`SalesPaidEvent` 支持 V4；新增退款消费者与 `statistics_refund_events` 写入；`sales-report` 追加退款/净额字段；`product-ranking` 支持 `sort=amount` 与 `grossAmount/amountComplete`；新增 `/statistics/admin/channel-distribution`。
- [x] 契约测试与单元测试（V3/V4 混合、退款幂等、跨期口径、`amountComplete`）。
- [x] 管理端：报表退款/净额列、菜品排行按销售额切换、渠道分布面板、类型与测试。
- [ ] 跨域指标：`comment-service` / `coupon-service` / `stock-service` / `order-service` 各自新增管理端汇总接口（独立排期，不在统计服务内实现）。

> 2026-12-29 P2 执行说明：后端按项目约定未运行 Maven，仅做源码静态核对；三份迁移脚本（`order_db/V18`、`statistics_db/V4`、`statistics_db/V5`）已编写并检查，未在开发库执行。管理端 `npm run type-check`、`npm run test`（22 文件 117 用例）、`npm run build` 全部通过。新增 MQ 绑定：`order-refunded-v1`（生产组 `order-refund-outbox-v1`，消费组 `statistics-refund-v1`，重试 16 次进死信）；销量事件 V4 与 V3 共用 `order-paid-sales-v2` 主题，由 `version` 区分，消费侧 `SalesProjectionServiceImpl` 对旧消息缺失的渠道/行金额按兼容规则跳过比较。`payment-service` 渠道成功率汇总接口仍待确认，未纳入本次实施。

### P3（架构治理）

- [x] `statistics_db`：日/月预聚合表（支付、退款、菜品、渠道、时段维度）与重建脚本。
- [x] 定时任务：按日增量汇总、历史回填、与事实表对账（差异告警/日志）。
- [x] 查询缓存：管理端报表短时缓存（按范围/区间/粒度做键，写事件或定时任务失效）。
- [x] 统计口径文档：字段定义、时间归属、退款口径、餐次划分、权限与范围规则。
- [x] 导出审计与频次限制；预聚合后放宽区间上限。

> 2026-12-29 P3 执行说明：后端按项目约定未运行 Maven，仅做源码静态核对（含括号平衡与构造器调用点检查）；迁移脚本 `statistics_db/V6__create_preaggregation_tables.sql` 与人工重建脚本 `rebuild_preagg.sql` 已编写并检查，未在开发库执行。
>
> 实施要点：
> - 预聚合表 5 张（`statistics_preagg_sales` / `hourly` / `product` / `channel` / `meta`），只物化已结束的自然日/月；`StatisticsPreAggregationWriter` 单事务先删后插，`StatisticsPreAggregationJobs` 提供历史回填、按日增量、近端重建（默认 3 天）与对账（默认 7 天）四类任务，均抢 `ScheduledTaskLock` 租约；对账差异写 `ERROR` 日志并重算差异日/完整月、递增版本、失效缓存。
> - 读取侧：`StatisticsPreAggregationService` 判断覆盖（整天零点且落在 `[first_materialized_date, last_materialized_date]`，两端月初走 `MONTH`，否则 `DAY`）；`AdminReportSupport` 覆盖时放宽区间上限（固定 1096 天；趋势 HOUR 31 / DAY 366 / WEEK 1096 / MONTH 3650 / YEAR 7300 天），未覆盖或异常回退事实表并沿用原上限；五个管理端查询服务（经营报表/概览/菜品排行/时段/渠道）接入预聚合读取与短时缓存；区间退款订单数在预聚合路径仍回查 `statistics_refund_events` 按订单去重。
> - 缓存：`AdminReportCacheService` 版本化键（`statistics:report:cache:{version}:{namespace}:{sha256}`），默认 TTL 60 秒；支付/退款投影在事务提交后递增版本失效，缓存异常回源。导出：`AdminReportExportGuard` 按操作者固定窗口限流（默认 10 次 / 600 秒，超限 429）；`exportCsv` 成功/失败均记录 `REPORT_EXPORT` 审计。
> - 文档：新增 `docs/services/statistics/STATISTICS_CALIBER.md`；同步 `statistics-service/README.md`、`docs/architecture/api/API_DOCS.md`、`docs/database/DATA_DICTIONARY.md`。
> - 测试源码：新增 `AdminReportSupportRangeTest`、`AdminReportExportGuardTest`、`AdminReportCacheServiceTest`、`StatisticsPreAggregationServiceImplTest`，并同步既有测试构造器参数；均未运行 Maven。
> - 遗留：§11 待确认项 1–4、6–7 仍未拍板（本次按文档推荐口径实现）；`payment-service` 渠道成功率汇总接口与 §6.3 跨域指标（comment/coupon/stock/order）仍独立排期；预聚合运行联调、回填/对账实际效果待服务启动后验证。

---

## 13. 关联文档

- `docs/services/statistics/SALES_RANKING.md`：学生端销量榜与月售读模型。
- `docs/architecture/api/API_DOCS.md`：现有管理端经营报表接口与参数约定。
- `docs/architecture/system/ARCHITECTURE.md`：统计服务定位与跨模块链路。
- `docs/database/migrations/statistics_db/`：统计库迁移脚本。
- `docs/database/migrations/order_db/`、`payment_db/`：订单与支付事实表。
- 管理端 `AGENTS.md`、`DESIGN.md`、`UX-CONTRACT.md`：前端实现约束。
