# 学生端销量榜与月售读模型

> 学生端「收藏榜」与销量榜共用排行榜页与 `/statistics/rankings` 路径前缀，口径与实现见
> [FAVORITE_RANKING.md](FAVORITE_RANKING.md)。

## 当前实现

销量查询归 `statistics-service`（9111），不再由订单服务直接汇总订单或维护活动排行榜。订单服务仍是订单及首次支付事实的所有者，并通过本地事务
outbox 发布销量事件。

```text
支付成功时间 success_time
        ↓
order-service：支付状态 CAS + orders.paid_at + 销量 outbox（同一事务）
        ↓ RocketMQ：order-paid-sales-v2（新事件）/ order-paid-sales-v1（兼容消费）
statistics-service：事件幂等落库 + 订单明细快照 + ALL/MONTH 汇总
        ↓
MySQL statistics_db（事实与可重建汇总） → Redis ZSet（累计榜缓存）
        ↓
Gateway → CUSTOMER 学生端
```

统计服务读取 CUSTOMER JWT，并再次拒绝非顾客角色。旧订单排行榜地址只保留为带原始 Authorization 透传的兼容代理；新学生端直接调用统计服务路由。

## 统计口径

- 只累计成功支付订单的菜品原始购买份数；待支付和已取消订单不计入。
- 退款不冲减历史销量。退款金额和净营收属于后续财务统计，不混入销量口径。
- 月份取支付服务持久化的 `payments.success_time`，首次支付时写入 `orders.paid_at`；订单后续状态变化不得改写。
- 月售使用 `Asia/Shanghai` 自然月。首次支付的日期决定归属月份，不使用下单时间或更新时间推测。
- 商品按下单时菜品 ID、名称、窗口和份数快照统计；同一菜品在不同窗口分别计数。
- 榜单分三种周期：`period=ALL`（默认）为全站累计总榜，读 Redis 累计 ZSet；`period=MONTH` 为当前自然月月榜，读 MySQL `MONTH` 汇总（`Asia/Shanghai` 当前月）；`period=WEEK` 为当前 ISO 自然周周榜（周一至周日），读 MySQL `WEEK` 汇总，周键为 `YYYY-Www`（跨年周取 ISO 周所属年份，与 `YEARWEEK(paid_at, 3)` 一致）。月榜与周榜均不经过 Redis，跨月/跨周后旧周期数据自动退出榜单。三者 `limit` 均为 1-100（默认 50），份数相同时月榜/周榜按菜品编号、窗口编号升序保证名次稳定；非法 `period` 返回 400，不静默降级为总榜。
- 学生端排行榜页提供「总榜 / 月榜 / 周榜」切换，切换时重新请求并复用同一列表结构；榜单失败不展示假数据。
- 新支付事件在本地事务内同时累加 ALL、MONTH、WEEK 三套窗口与菜品汇总；V7 之前的存量 WEEK 汇总由迁移脚本按事实明细回填。

## 接口

| 学生端用途               | 网关地址                                               | 返回内容                                                               |
|--------------------------|--------------------------------------------------------|------------------------------------------------------------------------|
| 累计总榜（默认）         | `GET /api/statistics/rankings/sales?limit=50&period=ALL` | `{updatedAt, items:[{rank, productId, windowId, productName, sales}]}` |
| 当前自然月月榜           | `GET /api/statistics/rankings/sales?limit=50&period=MONTH` | 同上；按当前自然月已支付份数排序                                      |
| 当前自然周周榜           | `GET /api/statistics/rankings/sales?limit=50&period=WEEK` | 同上；按当前 ISO 自然周（周一至周日）已支付份数排序                    |
| 首页窗口本月销量         | `GET /api/statistics/windows/monthly-sales`            | `{items:[{windowId, sales}]}`                                          |
| 点餐页窗口及菜品本月销量 | `GET /api/statistics/windows/{windowId}/monthly-sales` | `{windowId, sales, products:[{productId, sales}]}`                     |
| 管理端经营报表           | `GET /api/statistics/admin/sales-report?windowId&restaurantId&bucket&compare&from&to` | 销售额、退款金额、净额、订单数、客单价、份数、分档口明细、食堂汇总、趋势（含份数）及对比基期（`STALL_MANAGER`/`RESTAURANT_MANAGER`/`GENERAL_MANAGER`） |
| 管理端首页概览           | `GET /api/statistics/admin/overview?windowId&restaurantId&bucket&compare=PREVIOUS&topLimit&from&to` | 标量、趋势、销售额前 N 档口与环比标量；`topLimit` 1-20 默认 8 |
| 管理端报表导出           | `GET /api/statistics/admin/sales-report/export?windowId&restaurantId&bucket&compare&from&to` | 与经营报表同参数的 CSV 附件（UTF-8 BOM，汇总/档口明细/趋势三段，含退款金额/净额） |
| 管理端菜品销量排行       | `GET /api/statistics/admin/product-ranking?windowId&restaurantId&limit&sort&from&to` | 菜品排行：`sort=quantity`（默认，按份数）或 `amount`（按明细行金额合计），`limit` 1-100 默认 20，实时区间上限 366 天（预聚合覆盖时放宽至 1096 天），菜名取区间内最近一笔明细快照；返回 `grossAmount` 与 `amountComplete` |
| 管理端时段分布           | `GET /api/statistics/admin/hourly-distribution?windowId&restaurantId&from&to` | 0-23 小时与早餐/午餐/晚餐/其他时段聚合（实时区间上限 366 天，预聚合覆盖时放宽至 1096 天） |
| 管理端支付渠道分布       | `GET /api/statistics/admin/channel-distribution?windowId&restaurantId&from&to` | 各渠道 `orderCount`/`grossAmount`/`paidQuantity`/`share`，无渠道归 `UNKNOWN`（实时区间上限 366 天，预聚合覆盖时放宽至 1096 天） |

端点仅提供聚合数据，不返回订单号、用户标识、支付凭证或支付明细。首页批量获取所有窗口，点餐页按窗口一次获取菜品数据，避免逐窗口/逐菜品请求。

## 写入、幂等与恢复

1. 支付服务把数据库中的 `success_time` 传给订单内部接口。订单服务仅允许待支付状态 CAS 的胜者首次写入 `paid_at` 和销量
   outbox； outbox 与状态在同一个 `order_db` 事务内提交。
2. 订单 outbox 发布器同步等待 RocketMQ 发送确认，确认后标记已发布；失败保留待发送记录并退避重试。网络发送不放在支付状态数据库事务中。
3. 新 V3 消息包含支付时间、窗口、应付金额和订单菜品快照；V4 消息（与 V3 共用 `order-paid-sales-v2`，由 `version` 区分）
   追加支付渠道 `channelCode` 与每条明细的 `lineAmount`，统计侧写入 `channel_code` 与 `line_amount`。统计服务仍消费 V1/V2 旧消息；
   旧消息不携金额时，通过带内部令牌的订单只读接口取得已支付快照。旧消息缺失渠道/行金额时重复校验跳过对应字段，兼容迁移回填后的历史行。
4. 退款完成事件走独立链路：订单服务退款单置 `SUCCESS` 时同事务写 `order_refund_outbox`，发布到 `order-refunded-v1`；统计服务消费后
   按 `refund_id` 幂等写入 `statistics_refund_events`。退款按完成时间 `refunded_at` 归属区间，不冲减原支付区间的销量与销售额，
   报表净额 = 区间销售额 − 区间退款金额。
4. 统计服务在 `statistics_db` 本地事务中写入订单事实、菜品明细及窗口/菜品 ALL 与 MONTH 汇总。事件键和订单号唯一约束使 MQ
   至少一次投递可重复消费而不重复累计。
5. MySQL 事务提交后才更新 Redis。Redis ZSet 是累计榜缓存，不是事实源；更新失败可安全重试，缓存缺失或版本落后时使用 MySQL
   汇总重建。Lua 将缓存内订单去重、ZSet 更新和版本推进原子化，分布式锁保护重建过程。
6. 统计接口失败不阻塞首页或菜单核心数据；学生端月售显示 `--`。支付刚成功到 MQ 投影完成之间允许短暂延迟。

## 开发库迁移及本次核对

- `docs/database/migrations/order_db/V12__order_paid_at.sql` 为订单添加 nullable `paid_at`，只用真实成功支付记录回填空值；脚本固定
  `utf8mb4`，避免命令行字符集导致中文状态筛选漏记。
- `docs/database/migrations/statistics_db/V1__create_sales_read_model.sql`
  创建事实表、明细表、窗口/菜品汇总、投影版本及最小权限服务账号，并从已有订单与支付事实初始化读模型。
- `docs/database/migrations/statistics_db/V3__add_sales_event_amount.sql` 为事实表增加 `payable_amount` 金额快照，
  并从 `order_db.orders.payable_amount` 回填历史事件；脚本可重跑，列已存在时跳过 ALTER。
- 2026-11-30 已在开发库执行 V3：12 个事件全部回填金额，与订单库不一致行数为 0，金额合计 219.50；重复执行结果不变。
- `docs/database/migrations/statistics_db/V7__add_weekly_sales_totals.sql` 将窗口/菜品汇总表 `period_key` 放宽为 `VARCHAR(10)` 以容纳 `YYYY-Www` 周键，
  更新 `period_type`/`period_key` 注释为 ALL/MONTH/WEEK 三周期，并按事实明细回填历史 WEEK 菜品与窗口汇总（`YEARWEEK(paid_at, 3)` ISO 周口径）。
  2026-12-29 已在本机 Windows MySQL80（`127.0.0.1:9095`）以 root 执行，执行前备份两张汇总表至 `.local/statistics_totals_backup_before_v7.sql`。
  核验结果：WEEK 菜品汇总总份数 31 与 ALL 累计 31 一致，WEEK 窗口汇总与菜品汇总逐周合计一致；`period_type`/`period_key` 中文注释
  `HEX(LEFT(column_comment,2))` 分别为 `E6B187`（汇）与 `E591A8`（周），无二次编码；脚本连续重跑退出码均为 0。
  另已用 javac 静态编译本次修改的 8 个后端源码文件（未运行 Maven），并用脚本测试验证前端三周期接口与切换逻辑。
- P2 迁移脚本已编写但尚未在开发库执行：`order_db/V18__add_pay_channel_and_refund_outbox.sql`（`orders.pay_channel`、`order_refund_outbox` 与渠道回填）、
  `statistics_db/V4__add_admin_analytics_fields.sql`（`channel_code`、`line_amount` 与回填）、`statistics_db/V5__create_refund_events.sql`（退款事实表）。
  执行后需按 `HEX(column_comment)` 核验中文注释并确认旧行回填覆盖率。
- 2026-11-13 已备份 `order_db`、`payment_db` 后执行两份脚本。最终核验：18 笔订单中 12 笔成功支付可关联，`paid_at`
  与成功支付时间不一致为 0，未支付订单写入 `paid_at` 为 0；事实表 12 个订单事件、14 条菜品明细、共 28 份。
- 窗口及菜品汇总均为累计 28 份；按支付月份为 2026-10 共 25 份、2026-11 共 3 份；投影版本 12。应用账号只获 `statistics_db`
  的读写权限，凭配置登录读取事实表成功。
- 首次运行时发现 CLI 字符集未固定，DDL 成功但中文状态回填未命中；检查确认没有写入错误销量。脚本补上 `SET NAMES utf8mb4`
  后重跑，并完成以上核验。
-
备份文件、SHA-256、服务端口和当前未验证项见 [统计读模型实施计划](../../superpowers/plans/2026-11-13-statistics-sales-read-model.md)。

## 验收边界

当前源码、配置与开发库迁移已完成；本次未运行 Maven、构建、测试或重启服务。统计服务、RocketMQ 消费、Redis 缓存重建、Gateway/Nacos
路由及 Android 真机显示仍需在用户启动最新服务后联调。旧版订单服务榜单消费者及重建任务已停用，历史类保留不代表它们仍参与运行。
