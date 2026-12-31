# 学生端菜品收藏榜

- 文档日期：2026-12-30
- 适用范围：`statistics-service`（统计投影与查询）、`user-service`（内部只读导出）、学生端 uni-app（`E:/order_system_cloud_user`）
- 关联文档：
  - 设计与实施计划：`docs/plans/statistics/FAVORITE_RANKING_PLAN.md`
  - 销量榜与月售读模型：`docs/services/statistics/SALES_RANKING.md`
  - 收藏表与发件箱迁移：`docs/database/migrations/user_db/V11__create_user_favorites.sql`、`V12__create_favorite_event_outbox.sql`
  - 统计库收藏榜迁移：`docs/database/migrations/statistics_db/V8__create_favorite_ranking_tables.sql`

## 1. 口径

| 榜单 | period | 口径 | 数据来源 | 排序 |
|---|---|---|---|---|
| 收藏总榜 | `ALL`（默认） | 当前净收藏人数：此刻仍有效收藏该菜品的去重学生数，取消即扣减 | `statistics_favorite_states` 中 `active=1` 行数 | `favoriteCount DESC, productId ASC` |
| 收藏月榜 | `MONTH` | 本月新增收藏去重人数：`Asia/Shanghai` 当前自然月内 `active=1` 收藏事实按用户去重 | `statistics_favorite_events` | 同上 |
| 收藏周榜 | `WEEK` | 本周新增收藏去重人数：ISO 自然周（周一 00:00 至下周一 00:00，`YYYY-Www`）内 `active=1` 收藏事实按用户去重 | `statistics_favorite_events` | 同上 |

- 只统计菜品收藏（`targetType=PRODUCT`），窗口/店铺收藏（`WINDOW`）不进入任何统计表。
- 同一学生同一菜品同周期内「收藏 → 取消 → 再收藏」事实表可能有多条 `active=1`，但按 `user_hash` 去重只算 1 人。
- 时间一律按 `Asia/Shanghai` 解释，以发件箱 `changed_at` 归属周期；`MONTH` 周期键 `YYYY-MM`，`WEEK` 周期键 `YYYY-Www`（跨年周取 ISO 周所属年份）。
- 隐私：统计库不保存明文 `user_id`，只保存 `HMAC-SHA256(userId, secret)` 的 64 位小写十六进制哈希 `user_hash`；接口只返回 `productId` 与人数。
- 已下架/不可购买菜品由前端补全菜单后过滤并重排名次，统计侧忠实聚合。

## 2. 数据流

```text
学生收藏 / 取消收藏（user-service 本地事务）
        ↓
user_db.user_favorites + user_favorite_event_outbox
        ↓ 已有 outbox 发布器（RocketMQ 主题 user-favorite-changed-v1）
statistics-service 独立消费组 statistics-favorite-ranking-v1
        ├─ 实时消费：同一事务写 statistics_favorite_events + statistics_favorite_states
        └─ 启动后台回填：拉取 /internal/users/favorite-events（发件箱历史）与
           /internal/users/recommendations/favorites（当前有效关系快照，补 sourceVersion=0 老收藏）
        ↓
Gateway → GET /api/statistics/rankings/favorites?period=ALL|MONTH|WEEK → 学生端排行榜「收藏榜」
```

## 3. 数据表（V8）

| 表 | 作用 | 关键约束 |
|---|---|---|
| `statistics_favorite_states` | 当前收藏状态投影，服务总榜净收藏人数 | 主键 `(product_id, user_hash)`；`active=0` 保留为取消墓碑；索引 `(active, product_id)` |
| `statistics_favorite_events` | 收藏/取消不可变事件事实，服务月/周新增去重人数 | 主键 `event_id`（`favorite:{outboxId}`）；唯一键 `source_version`；索引 `(active, changed_at, product_id)` |
| `statistics_favorite_backfill_meta` | 回填进度元数据（固定单行 `meta_id=1`） | `last_event_id`、`snapshot_completed`、`backfill_completed_at` |

## 4. 实时消费与幂等

- 绑定：`application-statistics-mq.yml` 新增 `favoriteStatisticsChanged`，目的地 `user-favorite-changed-v1`，消费组 `statistics-favorite-ranking-v1`，`content-type: application/json`，错误处理器沿用 `salesStatisticsRetryError`（`max-attempts: 1`，RocketMQ 重投 16 次进死信）。
- 消息字段与用户服务 `FavoriteChangedEvent` 一致：`{eventId, userId, targetType, targetId, active, changedAt}`；`eventId` 必须匹配 `favorite:([1-9][0-9]{0,18})`，非法直接抛错。
- `targetType=WINDOW` 直接确认消费，不写统计表；仅 `PRODUCT` 进入投影。
- `FavoriteProjectionServiceImpl.applyEvent` 在同一本地事务内：
  1. 计算 `user_hash`；
  2. `INSERT IGNORE` 写事实表，冲突时回查逐字段比对（`source_version`、`product_id`、`user_hash`、`active`、`changed_at` 毫秒精度），一致吸收、不一致抛异常回滚交 MQ 重试；
  3. 状态表版本条件 upsert：仅当 `VALUES(source_version) > source_version` 才覆盖 `active`/`changed_at`，版本比较在 SQL 行锁内完成，实时消费与历史回填并发安全。
- 乱序：取消墓碑（`active=0`）保留，迟到的旧收藏事件不能复活；事实表按真实发生时间计入所属周期，同一人同周期去重。

## 5. 历史回填

- 启动就绪后由 `FavoriteBackfillServiceImpl` 守护线程后台执行（`statistics.favorite.backfill.enabled` 控制，默认开启），失败指数退避重试，不阻塞启动与健康检查。
- 阶段一（发件箱回放）：分页调用 `GET /internal/users/favorite-events`（`X-Internal-Token`），首屏固定 `watermark`，后续原样传回；每页独立事务投影并推进 `last_event_id`，重启续跑。
- 阶段二（当前有效关系快照）：分页调用 `GET /internal/users/recommendations/favorites`；`sourceVersion=0` 的老收藏只写状态表贡献总榜，不伪造事件事实进入月/周新增；`sourceVersion>0` 由版本保护自然去重。
- 阶段三：写入 `backfill_completed_at`，之后仅依赖实时 MQ 增量。
- `user-service` 新增内部接口 `GET /internal/users/favorite-events`：`afterId`（默认 0）、`watermark`（首屏省略）、`limit`（默认 200，范围 1-500）；响应 `{watermark, items:[{id,userId,targetType,targetId,active,changedAt}], nextCursor, hasMore}`，网关不路由，强制校验内部令牌。

## 6. 查询接口

`GET /api/statistics/rankings/favorites?period=ALL|MONTH|WEEK&limit=50`

- 权限：`@PreAuthorize("hasRole('CUSTOMER')")`；未登录 401，非顾客 403。
- `period` 缺省 `ALL`，忽略大小写与首尾空白；非法值 400「榜单周期仅支持 ALL、MONTH 或 WEEK」。
- `limit` 缺省 50，范围 1-100；越界 400「榜单数量应在 1 到 100 之间」。
- 响应：

```json
{
  "code": "COMMON_000",
  "data": {
    "period": "MONTH",
    "periodKey": "2026-12",
    "updatedAt": "2026-12-29T09:30:00Z",
    "items": [{ "rank": 1, "productId": 12, "favoriteCount": 86 }]
  }
}
```

- `periodKey`：`ALL` 为 `ALLTIME`，`MONTH` 为 `YYYY-MM`，`WEEK` 为 `YYYY-Www`。
- `updatedAt`：总榜取 `MAX(states.updated_at) WHERE active=1`；月/周取区间内 `MAX(events.created_at) WHERE active=1`；空榜取当前 UTC 时间。
- 空榜返回 `items: []`，不补零、不补假数据。
- 一期不使用 Redis 缓存，MySQL 查询即权威。

## 7. 配置项

| 配置 | 环境变量 | 默认 | 说明 |
|---|---|---|---|
| `statistics.favorite.hash-secret` | `STATISTICS_FAVORITE_HASH_SECRET` | `dev-only-favorite-ranking-hash-secret-2026`（仅本地开发） | HMAC-SHA256 密钥；生产必须注入且上线后固定，更换需全量重建收藏统计表 |
| `statistics.favorite.backfill.enabled` | `STATISTICS_FAVORITE_BACKFILL_ENABLED` | `true` | 启动后台回填开关 |
| `statistics.favorite.backfill.page-size` | `STATISTICS_FAVORITE_BACKFILL_PAGE_SIZE` | `200` | 发件箱导出页大小（1-500） |
| `statistics.favorite.backfill.snapshot-page-size` | `STATISTICS_FAVORITE_BACKFILL_SNAPSHOT_PAGE_SIZE` | `100` | 当前有效收藏快照页大小（1-100） |
| `statistics.favorite.backfill.retry-base-ms` | `STATISTICS_FAVORITE_BACKFILL_RETRY_BASE_MS` | `5000` | 失败重试基础退避 |
| `statistics.favorite.backfill.retry-max-ms` | `STATISTICS_FAVORITE_BACKFILL_RETRY_MAX_MS` | `300000` | 失败重试最大退避 |

## 8. 学生端展示

- 排行榜页页头新增「销量榜 / 收藏榜」分段切换，周期沿用「总榜 / 月榜 / 周榜」三个 tab，两者任一变化都清空列表并重新请求；旧响应按请求序号丢弃。
- 收藏榜调用 `fetchFavoriteRanking(period)` 获取 `{rank, productId, favoriteCount}`，再通过共享工具 `common/product-enrich.uts`（`fetchProductImages` + `fetchWindowMenu`）补全菜名、窗口、图片；不可购买菜品过滤后按展示顺序重排名次 1..N。
- 文案：页头范围「当前净收藏 / 本月新增收藏 / 本周新增收藏 · TOP 50」，数值下方统一「人收藏」，空榜文案与底部说明按计划 §10.2；不展示额外统计原理解释。
- 下拉刷新失败保留旧列表并提示原因；菜品信息补全失败不伪造菜名，提示稍后重试。
- 收藏列表页 `pages/favorites/list.uvue` 同步复用 `common/product-enrich.uts`，行为保持不变。

## 9. 开发库迁移与本次验证

- 2026-12-30 已在本机 Windows MySQL80（`127.0.0.1:9095`）以 root 执行 `docs/database/migrations/statistics_db/V8__create_favorite_ranking_tables.sql`，连续执行两次均退出码 0（幂等）；三张表与索引建成，`statistics_favorite_backfill_meta` 初始化 `meta_id=1`。
- 注释编码核验：`information_schema.columns` 中文注释 HEX 不含双重编码字节（`C3A5` 计数为 0）；已用 `statistics_service` 应用账号实际查询三张表与索引，权限正常。
- 后端未运行 Maven，仅用 `javac` 静态编译新增/修改的 `user-service` 与 `statistics-service` 源码及 4 个单元测试类通过；前端 `node scripts/test-sales-ranking.cjs` 与 `node scripts/test-favorite-ranking.cjs` 通过。
- 运行期联调（启动服务、RocketMQ 订阅与消费、真实收藏/取消后榜单变化、回填与页面展示核对）尚未执行，需在用户授权启动/重启服务后验证。
