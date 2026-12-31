# 评论服务首期

## 范围与状态

2026-10-28 新增 comment-service（端口9105）和 comment-api
共享评分契约。首期提供已完成订单的菜品评价、本人/菜品分页、评价详情、评分汇总及商品侧异步评分投影。每笔订单的每道菜限评一次，评分1至5，正文1至1000字符，每份评价最多3张图片、5个最多20字符的标签。首期暂不含评论修改删除、商家回复、点赞、审核后台及前端入口；后续已扩展评价修改/软删除、自由讨论与商家回复、管理端菜品评价列表，见文末 2026-12-30 记录。

初始实现阶段只修改源码、必要依赖声明和部署配置；Java测试源码已补，未构建或端到端联调。后续MongoDB部署结果见下方；MySQL 迁移已按节执行并核验，Nacos 路由发布和业务服务启停仍未执行，也未运行 Maven。

## 接口

全部经过JWT认证，服务直连也验签、验证签发者和有效期、检查Redis注销黑名单，再解析UUID为内部用户ID。创建及本人列表仅CUSTOMER可用；不接收客户端指定的userId、windowId或作者姓名。

| 方法 | 网关路径                                               | 说明                                            |
|------|--------------------------------------------------------|-------------------------------------------------|
| POST | /api/comments                                          | 发布评价；必须携带稳定UUID格式的Idempotency-Key |
| GET  | /api/comments/me?limit=20&cursor=...                   | 本人评价                                        |
| GET  | /api/comments/me/pending-reviews/count                 | 待评价订单数（店铺或任一菜品缺评价）            |
| GET  | /api/comments/products/{productId}?limit=20&cursor=... | 菜品评价                                        |
| GET  | /api/comments/{commentId}                              | 评价详情                                        |
| GET  | /api/comments/products/{productId}/rating              | 评论服务权威评分汇总的短缓存                    |

创建示例：

```json
{
  "orderId": 14,
  "productId": 3,
  "score": 5,
  "content": "分量合适，味道很好",
  "imageFileKeys": [],
  "tags": [
    "分量足"
  ]
}
```

图片先使用现有文件上传接口，bizType=COMMENT_IMAGE，不指定bizRef；发布时提交fileKey，不接受任意图片URL。评论服务调用ManagedImageClient核验上传人、业务类型和文件格式后保存
imageFileKeys，查询时生成受控访问地址。

分页limit为1至50，cursor是上页返回的公开评论UUID；排序使用内部自增ID倒序，对外不暴露该ID。返回items、nextCursor、hasMore。公开详情不返回内部用户ID、订单ID或请求摘要。正文和标签是纯文本，未来界面必须按文本渲染，不按HTML解释。

## 授权、幂等和存储

发布通过Feign复用GET /orders/{orderId}，携带原始签名Bearer
Token，由订单服务校验本人归属；评论服务检查订单ID、已完成状态、窗口及实际购买菜品。网络/身份/订单校验失败时拒绝创建，不使用当前商品目录伪造购买事实。

内容先以随机UUID写MongoDB comments集合，再通过独立事务组件提交MySQL
comments、comment_rating_stats和comment_rating_outbox。数据库的 (order_id,product_id)唯一键兜底并发重复评价，
(user_id,request_key)唯一键兜底请求重试。同请求键同归一化内容返回原结果，不同内容返回409。

查询以MySQL已提交元数据为可见性依据，内容缺失返回明确失败。提交后Mongo
committed标记失败不回滚已提交评价，由任务补标；SQL失败不立即删除文档，避免提交结果不确定时误删。对账每小时扫描最多100条、创建超过24小时且未确认的文档，数据库明确不存在时才清理；数据库异常保留文档。MySQL事务限时15秒，Mongo设置连接、读和选服超时。跨库没有分布式事务，长期暂停中的写请求、数据库恢复等异常场景仍需人工核对，不能把宽限期当成分布式事务保证。

评分汇总Redis缓存30至60秒，包含无评价结果；Redis失败回源，数据库失败不伪造零评分。零评价的averageScore为null。首期尚未推广完整布隆过滤器、热点互斥与Sentinel防护，已登记为后续增强；不得宣称这些缓存防护已完成。

## MQ与评分投影

MySQL汇总行串行生成评分版本，outbox与评价同事务。评论服务同步发布product-rating-changed-v1主题，Broker确认后才标记发送成功；失败指数退避，最大约256秒。事件只含菜品ID、版本、总条数、总分等快照，不含用户信息和正文。

商品服务启用comment-mq
profile后，由product-rating-v1消费组接收事件，并在本库product_rating_stats中按revision原子覆盖。重复或旧版本不累加、不覆盖新值；消费者不吞异常，配置Broker最多重试16次，死信队列为%DLQ%product-rating-v1。MQ故障不会阻塞评论的MySQL提交，outbox留待重发。

每5分钟重置各菜品最新版本已发送事件，重新投递全量评分快照，用于修复商品投影被清空、消息遗漏等情况。这会产生可预期的重复消息，依赖版本幂等处理。首期只新增评价，未来审核、删除等逆向变更必须同步修改权威汇总、递增版本并写outbox，不能仅改status。

## 部署准备

1.
执行docs/database/migrations/comment_db/V1__create_comments.sql与product_db/V8__add_product_rating_projection.sql。给独立comment_service
MySQL账号授予comment_db的SELECT/INSERT/UPDATE权限；产品服务账号应具有product_rating_stats的SELECT/INSERT/UPDATE权限。SQL已提供中文表字段注释，没有跨服务外键或跨库业务查询。
2.
在本机.env填写COMMENT_DB_PASSWORD、MONGO_ROOT_PASSWORD、COMMENT_MONGO_PASSWORD等独立强密码，不提交.env。按用户要求，评论服务YAML提供本机开发的MySQL/MongoDB账号密码及既有Redis、Nacos和内部凭据默认值；IDE未设置环境变量时使用这些默认值，显式环境变量仍可覆盖。Compose的.env不会自动传给IDE。
3. Compose新增comment profile下的mongo:7.0，绑定127.0.0.1:
   27017，独立数据卷；root仅初始化，应用使用comment_service用户，只授予comment_db的readWrite。docker/mongo/01-comment-init.js仅在新数据卷执行，旧卷需单独迁移。不要删除数据卷来重跑初始化。
4. MQ初始化任务新增product-rating-changed-v1主题，4个读写队列。现有MQ容器不会因配置文件修改自动创建新主题，需部署时执行初始化任务。
5.
评论服务默认comment-mq；商品服务显式激活comment-mq。两边使用同一ROCKETMQ_NAMESERVER。未启用消息配置时outbox仍入库，异步投影不更新。JWT、Redis、Nacos、内部共享密钥和文件服务地址沿用现有环境配置。
6. 发布docs/nacos/gateway-service.yaml中的评论路由后，再进行新服务注册、订单归属、图片归属、并发幂等、Mongo/SQL故障、消息重试及真实SQL乱序更新验收。

本期未引入额外事务框架或改动下单、库存、支付逻辑。两个新模块的依赖由现有Spring Boot 3.5.6及Spring Cloud BOM管理，不升级项目框架版本。

## 本次静态验证

已执行tools/check-comment-contracts.py，校验模块XML、身份来源、订单购买事实、跨库写入顺序、唯一约束、公开字段与消息绑定。使用JavaParser对28个新增Java文件做语法解析、SnakeYAML对6份配置做解析，均无语法错误；Mongo初始化脚本通过node
--check；git diff --check通过。这些均为静态检查，不解析依赖是否可用、不进行Java类型检查，不代表JUnit、真实SQL、MongoDB或RocketMQ运行通过。

新增JUnit源码覆盖已完成订单与菜品事实、非完成状态拒绝、幂等重放、先内容后元数据、SQL失败保留正文、重复购买评价拒绝、字段验证、公开响应隐私、数据库异常时不清理Mongo内容。商品侧SQL重复/乱序、多实例并发、跨库故障和MQ重试/死信仍需实际基础设施验收。

## 2026-10-28 MongoDB部署结果

用户授权后已拉取mongo:7.0，创建并启动order-system-cloud-mongo-1及专用数据卷，映射127.0.0.1:
27017。已修复Compose默认值插值语法，使用:-而非Spring配置的冒号默认值。

管理员comment_admin在admin库认证，应用comment_service在comment_db认证。真实认证验证通过；确认应用账号只有comment_db的readWrite权限，comments集合与pending_orphan_scan索引已建立，临时文档写入、读取及清理均成功。容器凭据保存于本机被Git忽略的.env；应用账号密码也已按用户要求作为本地开发默认值写入评论服务YAML，本文档不重复密码。

此步骤只完成MongoDB容器部署，不表示评论服务已接通：MySQL评论库与商品评分表迁移、MQ新主题、Nacos路由发布、IDE环境变量及Java依赖构建/服务联调仍待完成。

## 2026-10-28 MySQL 初始化与图片引用改造

已按用户授权创建 comment_db 及 comments、comment_rating_stats、comment_rating_outbox 三表；product_db.product_rating_stats
也已创建。comment_service 账号已验证连接，并仅授予 comment_db 的 SELECT/INSERT/UPDATE。商品服务现有账号的 product_db
权限包含新表。修改前的 product_db 备份保存在用户目录 .codex/backups/order_system_cloud/comment_database_20261028_095637。

MongoDB 内容模型源码已改为 imageFileKeys，公开响应 images 继续返回 URL。图片引用迁移方案见
database/migrations/IMAGE_FILE_KEYS.md。用户明确要求暂不停止服务或迁移图片字段，因此当前 Mongo
数据未改（只读预检为0条文档），现有运行进程仍是旧代码；后续必须停服迁移后再使用新源码。

### 2026-10-28 图片数据库迁移已执行

用户进一步授权执行第二步后，确认9092/9093/9105均停止监听，已完成 MySQL 四表图片 fileKey 迁移及 Mongo
评论图片迁移。MySQL逐行核对及迁移后只读预检通过，旧URL列已移除，已有头像引用保留。Mongo当前无评论文档。备份及详细结果见
docs/database/migrations/IMAGE_FILE_KEYS.md。此记录替代上文“图片迁移暂未执行”的旧状态；三个业务服务保持停止，未构建或启动。

## 2026-11-06 评价图片限制

店铺整体评价和每道菜评价分别最多3张图片，数量互不占用。学生端保留系统相册逐张添加，显示已选数量，满3张隐藏添加入口；移除后可继续添加。提交校验、待确认记录解析和后端两类创建DTO同步限制为3张。历史已发布图片不截断、不迁移。单张上限为5MB（2026-12-01 起由文件服务的 `IMAGE` 类型组限制，容器上限抬到 25MB 以容纳文档组，故不再以容器 6MB 作为图片约束）。

前端评论回归新增店铺/菜品各自3张边界及移除后补传检查，执行通过；Vapor模板/原生规则检查通过。后端新增0/3/4张Bean
Validation回归源码，当前请求未授权Maven，未运行Java测试或重启服务；运行中的评论服务需加载新代码后生效。

## 2026-11-06 评论展示、分类分页和全量概览

学生端展示菜品图片、店铺及位置。四个原生筛选标签只写“全部、好评、差评、有图”；好评仅5分，差评仅1分，不提供中评标签。二至四分历史评价继续出现在全部；有图不限分数。不修改发布评分的1～5分规则。

### 查询接口（网关入口均加/api）

| GET路径                                     | 范围                   |
|---------------------------------------------|------------------------|
| /comments/products/{productId}              | 当前菜品               |
| /comments/me                                | 当前登录学生的菜品评价 |
| /comments/window-reviews/windows/{windowId} | 当前店铺               |
| /comments/window-reviews/me                 | 当前登录学生的店铺评价 |

以上保留cursor、limit（默认20、最大50），新增可选score（仅1或5，省略为全部）及hasImages=true（仅有图）。例如好评请求/comments/products/7?limit=20&score=5；有图请求/comments/products/7?limit=20&hasImages=true。下一页携带同一筛选条件及nextCursor。控制器从JWT获取本人范围，不接收客户端任意用户ID。错误分数拒绝；跨对象/用户/筛选的游标不能用来跳过其他范围的记录。

新增GET /comments/products/{productId}/summary和GET
/comments/window-reviews/windows/{windowId}/summary，ApiResponse.data字段为：

```json
{"reviewCount":10,"averageScore":4.2,"positiveCount":6,"negativeCount":1,"imageCount":3}
```

统计覆盖该对象全部可见评价，与当前筛选/分页无关；有图评价可同时属于好评或差评，不能把三类相加当总数。无评价时averageScore为null、数量均为0。两条评分比例以全部评价数量为分母，二至四分不并入好评或差评。不通过当前页凑统计、不伪造关键词/好评率。

### 图片投影与迁移

菜品图片引用仍由Mongo正文持有，MySQL
comments.has_images只做筛选投影：新发布时随元数据/评分/Outbox本地事务写入；历史数据由tools/migrate-review-image-filter.py对照Mongo回填。NULL表示未知，不能当成0。存在未知标记时summary.imageCount为null，有图查询明确返回暂不可用；不会悄悄漏掉旧评价。店铺图片在MySQL，has_images由JSON数组自动生成，新旧代码写入都能保持一致。

开发库V3评分索引、V4图片标记及索引已备份后执行，重复执行和原数量/评分核验通过。V4工具默认只读预检，--apply备份后迁移/回填；不删除正文、图片或历史评分。旧代码运行期间新增的未知记录，需在加载新代码后再运行回填工具。

34项真实Mapper临时表SQL检查以及前端回归/原生模板检查通过。后端测试源码已补，未运行Maven或重启；接口完整联调与Android带图场景待评论服务加载新代码后验收。

### 2026-11-06 评分MQ启用排查与执行

确认商品库读模型为0条，而评论权威汇总有2条；评分Outbox有2条待发送，最高重试177次。mqadmin查询确认product-rating-changed-v1主题无路由，商品默认profile仅search-mq，评分消费未默认启用。

已在现有Broker补建product-rating-changed-v1主题，4个读队列、4个写队列；路由已核验。商品application.yml默认include同时包含search-mq和comment-mq，保留搜索发布。只提前最新待发送快照的next_attempt_at，不改published_at，已由运行中的评论服务实际同步发送成功；Outbox现为总2、待发送0、已发送2。未直接填充商品读模型。

本次未运行Maven或重启服务。当前商品进程还未加载消费profile，读模型恢复的最终验收需商品服务重新加载配置后核对；重启按AGENTS.md待明确授权。原重试调度元数据备份位于C:
/Users/DELL/.codex/diagnostics/20261106-rating-mq/outbox-before-retry.tsv。

用户自行启动商品服务后复核：product_db.product_rating_stats已从0恢复为2条，评分消息已被实际消费，读模型恢复。Codex未运行Maven或重启服务。

## 2026-11-25 评价评论模型调整（后端已实施，迁移未执行）

首期文档中“暂不含商家回复”的表述已不再作为产品目标。经确认，评价区改为**自由评论**：登录顾客与业务管理角色都可以对菜品评价、店铺评价发表评论，也可以回复其他人的评论；商家角色以官方身份参与，不再是“每条评价仅一条商家回复”。系统管理员自 2026-12-04 起不参与评价区读写；自 2026-12-30 起可在举报受理页以举报处置名义隐藏被举报的讨论（见本文末「举报处置闭环」）。

设计稿见 [评价自由评论区设计](../../features/comment/COMMENT_REPLY_DESIGN.md)，关键变化如下：

- 新增 `review_discussion` 表，一条评价对应多条评论，取消旧稿的单条回复唯一键。
- 两层结构：顶层评论（楼层）+ 楼中楼回复；回复统一挂到楼层根节点，不开放无限嵌套。
- 评价列表只返回评论数量与前 3 条预览，完整评论走独立分页接口，避免 N+1。
- 发表/编辑/撤回只认作者本人；屏蔽评论需要档口管理范围，学生不能屏蔽他人。
- 评论不参与评分汇总、排序、推荐与评分 MQ，评分链路零改动。
- 防刷采用 Redis 固定窗口计数 + 分布式锁 + `request_key` 唯一键三层防护，复用 `common-redis` 既有能力，不新增限流基础设施。
- 通知新增 `REVIEW_DISCUSSION` 类型与 `REVIEW` 偏好分类，落库仍走 `SystemNotificationWriter`。
- 学生端的浏览、发表、撤回属于 CUSTOMER 功能；商家回复与屏蔽入口在 Vue 管理端，不在 uni-app 新增入口。

### 已实施的后端改动

- comment-service：新增 `review_discussion` 读写（`ReviewDiscussionMapper`/`ReviewDiscussionDO`）、
  `ReviewDiscussionService`（发表、回复、编辑、撤回、屏蔽、顶层与楼层分页、批量汇总）、
  `ReviewDiscussionController`（9 个接口方法）、消费准入 `DiscussionEligibilityService`、
  限流与提交锁 `DiscussionGuard`、通知客户端 `CommentNotificationClient`。
- 评价 VO：`CommentVO`、`WindowReviewVO` 新增 `discussionCount` 与 `discussions`，
  列表与订单详情按页批量汇总，不产生逐条查询。
- order-service：新增 `PurchaseFactMapper` 与 `GET /internal/orders/purchase-facts`，
  按"用户 + 菜品/档口"返回已完成订单的消费事实，只返回布尔值。
- notification-service：新增 `REVIEW_DISCUSSION` 类型、`REVIEW` 偏好分类、
  `NotificationMapper.unreadCount` 类型映射与 `POST /internal/notifications/review-discussion`。
- 学生端 uni-app（另一仓库）：评价卡片评论摘要与“查看全部/写第一条评论”入口、
  `pages/review/discussions` 评论页（顶层分页、楼层回复、发表/回复/编辑/撤回、商家标识）、
  通知中心评论区跳转；评论接口层补充分页解析与幂等键；我的评价页支持编辑评分/正文/标签与删除，
  个人中心显示待评价订单数。
- 待评价统计：`PendingReviewController`/`PendingReviewService` 通过订单服务
  `GET /internal/orders/review-candidates` 读取最近已完成订单明细，再批量比对店铺评价与菜品评价；
  只返回数量，按最近 200 个已完成订单计算。
- 评论完全不参与评分、排序、推荐与评分 MQ，评分链路零改动。

### 未完成项

- 管理端（Vue，另仓）的商家回复与屏蔽入口尚未接入。
- `V6__create_review_discussion.sql` 已于 2026-11-26 在开发库 9095 执行并核验：
  `comment_db.review_discussion` 建表成功，17 列、两个唯一键、三个普通索引与三条 CHECK 约束齐全，
  `comment_service` 账号已有 SELECT/INSERT/UPDATE 授权。回滚为先下线评论接口再 `DROP TABLE`。
- `V5__review_edit_and_delete.sql` 也已执行并核验：`comments.updated_at`、
  `window_reviews.status/updated_at`、状态与评分约束、`idx_window_review_user_status`、
  `idx_window_review_window_status` 均存在。执行前 `window_reviews` 缺少 `status`，
  会导致评价编辑/删除与待评价查询直接失败。
- notification V7/V8 也已执行并核验：只重写 `biz_type` 与偏好分类的列注释，增加 COUPON、COMMENT、
  WINDOW_REVIEW、REVIEW 说明，不改变列类型、长度与数据。
- 未运行 Maven、未构建、未重启任何服务，Java 源码仅做静态检查；
  单元测试源码已同步构造参数，但未执行；学生端仅做 Node 静态与行为校验，未构建、未联调。
- 学生端与管理端前端未接入（分别在 uni-app 与 Vue 管理端仓库）。

## 2026-11-26 匿名评价（已实施，V7 已执行）

评价发布支持按“店铺评价 / 单道菜评价”分别勾选匿名，默认仍为实名，旧客户端不传字段时行为不变。

- 数据结构：`comments` 与 `window_reviews` 新增 `anonymous TINYINT(1) NOT NULL DEFAULT 0`，
  真实昵称仍完整保存在 `author_name`，不因匿名而丢失；只把匿名意图作为独立标记保存。
- 幂等：匿名意图随评分、正文、图片和标签一起进入请求摘要，同一 `Idempotency-Key` 先实名后匿名
  会返回 409，避免重试时静默改变展示方式。
- 脱敏：所有读取路径（列表、订单详情、详情、修改回显）共用同一套视图拼装，匿名评价的昵称保留首字、
  其余字符替换为星号，头像返回空串由客户端回落到默认头像；作者编号仍在服务端保留，供权限校验与追溯。
- 修改与删除：匿名状态随原评价保留，编辑不会自动转回实名；暂不支持在编辑时切换匿名，避免
  匿名意图在不明确的场景下被改写。
- 学生端：发布页每份评价增加“匿名评价”勾选，勾选状态写入待确认草稿，网络超时重试不会丢失。
- 迁移：`docs/database/migrations/comment_db/V7__review_anonymous_option.sql` 已于 2026-11-26
  在开发库 9095 执行并核验，两表列类型、非空、默认值 0 与中文注释均正确，历史评价保持实名。
- 未验证项：未运行 Maven、未构建、未重启服务，后端仅做源码静态检查；学生端发布页通过定向
  Vapor 模板/编译门禁，真机勾选、发布与列表展示待联调验收。

## 2026-12-30 评价改删角色调整与管理端菜品评价列表（G2）

按确认口径，评价修改/删除仅允许作者本人、餐厅经理（本餐厅范围）与总经理（全平台）；店主退出评价改删，只保留讨论回复与隐藏能力；系统管理员不参与评价管理。

| 动作 | CUSTOMER（作者本人） | 店主 | 餐厅经理 | 总经理 | 系统管理员 |
|---|---|---|---|---|---|
| 修改/软删除菜品评价、窗口评价 | ✅ | ❌ 直接调用 403 | ✅ 本餐厅下属档口 | ✅ 全平台 | ❌ 403 |
| 查看管理端菜品评价列表 | ❌ | ❌ | ✅ 本餐厅下属档口 | ✅ 全平台 | ❌ |
| 回复评价讨论、隐藏讨论 | 本人发表/撤回/编辑自己的讨论 | ✅ 保留 | ✅ 本餐厅范围 | ✅ 全平台 | ❌ |
| 查看窗口评价与全平台评价流 | — | ✅ 按档口 | ✅ 按档口 | ✅ 按档口与全平台 | ❌ |

- 管理端菜品评价接口：`GET /comments/admin/products?windowId=&cursor=&limit=&score=&hasImages=`，角色注解 `hasAnyRole('RESTAURANT_MANAGER','GENERAL_MANAGER')`，服务层 `ReviewAuthorityServiceImpl.requireManagerRole` 再次校验。传入 `windowId` 时先校验操作者范围，越范围 403；不传时按操作者可见档口集合过滤，总经理平台范围不限档口。餐厅范围通过商品服务 `/internal/windows/ids` 展开，失败返回 503 fail-closed。游标与范围/筛选不匹配返回 400，`has_images` 未回填时带图筛选返回 503。
- 响应条目含评价 ID、菜品 ID/名称、档口 ID/名称、作者名/头像（匿名评价沿用公开脱敏口径）、评分、正文、图片、标签、时间、讨论数与讨论预览。菜品名称由商品服务 `/internal/products/names`、档口名称由 `/internal/windows/names` 批量补全（每批 ≤100），展示名称查询失败降级为 null，不阻断评价正文返回。
- 写接口按角色表达式与审计：`PUT/DELETE /comments/{commentId}` 与 `PUT/DELETE /comments/window-reviews/{reviewId}` 的角色均为 `CUSTOMER`、`RESTAURANT_MANAGER`、`GENERAL_MANAGER`；`@Audited` 角色为 `RESTAURANT_MANAGER`、`GENERAL_MANAGER`，动作分别为 `COMMENT_UPDATE/COMMENT_DELETE` 与 `REVIEW_UPDATE/REVIEW_DELETE`。删除为软删除，评分汇总与 Outbox 按既有链路同步更新，学生端列表、评分与汇总立即不可见。
- 管理端评价页按角色展示「菜品评价 / 窗口评价」页签与删除按钮（仅餐厅经理、总经理），店主仅保留窗口评价讨论回复/隐藏；前端隐藏不作为安全边界。
- 未验证项：本轮未运行 Maven、未编译或执行后端单元测试，仅补齐测试源码并做静态检查；管理端类型检查与相关单测已通过，运行期联调待执行。
## 2026-12-30 举报处置闭环（G3）

举报受理归属用户服务，本服务提供两个内部能力配合（网关不路由，均需 `X-Internal-Token`）：

| 方法与路径 | 说明 |
|---|---|
| `GET /internal/comments/discussions/{discussionId}/source` | 按讨论反查所属评价的档口与餐厅，供用户服务固化举报来源归属；讨论不存在返回 404，档口缺失或商品服务调用失败返回 503 |
| `POST /internal/comments/discussions/{discussionId}/hide` | 以举报处置来源（`REPORT:<reportId>`）隐藏讨论；已隐藏幂等成功，作者已撤回的讨论返回冲突 |

- 角色与数据范围由用户服务受理侧校验并在审计中留痕，本服务只做凭据校验、参数校验与归属查询。
- 隐藏来源标注 `REPORT:<reportId>`，评论服务据此写自己的审计，事后可追溯「谁、因哪条举报、隐藏了哪条讨论」。
- 用户服务侧的动作先执行、成功后才改举报状态；动作失败整体回滚，不会出现「显示已处置但内容仍可见」。
- 管理员仍不参与评价改删与评论回复：隐藏入口只挂在举报受理队列上，`PUT/DELETE /comments/**` 的角色口径与 G2 保持一致。
