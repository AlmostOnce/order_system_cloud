# 数据库中文数据字典

覆盖当前九个业务数据库；金额单位为元，数量单位为份。统计读模型中的销量按已支付订单原始购买份数计算，退款不冲减。

## user_db.users：用户账户表，保存登录身份、角色及账户余额

| 字段              | 类型          | 中文说明                                                                                                             |
|-------------------|---------------|----------------------------------------------------------------------------------------------------------------------|
| user_id           | bigint        | 用户内部自增主键，仅用于数据库及服务间关联                                                                           |
| user_uuid         | char(36)      | 对外稳定随机用户标识，UUID第四版，不作为登录密码                                                                     |
| username          | varchar(64)   | 用户展示昵称，不再作为登录账号                                                                                       |
| role_code         | varchar(32)   | 角色编码：CUSTOMER顾客、STALL_MANAGER店主、RESTAURANT_MANAGER食堂经理、GENERAL_MANAGER总经理、SYSTEM_ADMIN系统管理员 |
| balance           | decimal(12,2) | 账户可用余额，单位元                                                                                                 |
| password_hash     | varchar(255)  | 登录密码的BCrypt哈希，禁止保存明文                                                                                   |
| pay_password_hash | varchar(100)  | 独立支付密码的BCrypt哈希，空值表示尚未设置                                                                           |
| avatar_file_key   | char(32)      | 用户头像文件键，空值使用默认头像                                                                                     |
| status            | tinyint       | 账号状态：1启用，0停用                                                                                               |
| version           | int           | 乐观锁版本号，用于并发更新校验                                                                                       |
| created_at        | datetime(3)   | 记录创建时间                                                                                                         |
| updated_at        | datetime(3)   | 记录最后更新时间                                                                                                     |
| deleted_at        | datetime(3)   | 逻辑删除时间，空值表示未删除                                                                                         |
| email             | varchar(254)  | 登录邮箱，去除首尾空白并转小写，历史账号可为空                                                                       |
| user_no           | char(10)      | 系统生成的十位永久用户号，可用于登录                                                                                 |

## user_db.user_data_scopes：用户数据范围授权表，限定管理人员可操作的窗口、食堂或全平台范围

| 字段       | 类型            | 中文说明                                                 |
|------------|-----------------|----------------------------------------------------------|
| scope_id   | bigint unsigned | 数据范围授权记录主键                                     |
| user_id    | bigint          | 关联用户内部主键，引用用户服务的用户记录                 |
| scope_type | varchar(20)     | 授权范围类型：WINDOW窗口、RESTAURANT食堂、PLATFORM全平台 |
| scope_ref  | bigint          | 授权目标内部主键：窗口编号或食堂编号，全平台范围固定为0  |
| created_at | datetime        | 记录创建时间                                             |
| updated_at | datetime        | 记录最后更新时间                                         |

## user_db.balance_records：用户余额变动流水表，用于充值、消费和退款对账

| 字段          | 类型            | 中文说明                                                   |
|---------------|-----------------|------------------------------------------------------------|
| record_id     | bigint unsigned | 余额流水主键                                               |
| user_id       | bigint          | 关联用户内部主键，引用用户服务的用户记录                   |
| change_type   | varchar(20)     | 余额变动类型：RECHARGE充值、PAY消费、REFUND退款            |
| amount        | decimal(10,2)   | 本次变动金额，单位元，收支方向由变动类型确定               |
| balance_after | decimal(10,2)   | 本次变动完成后的账户余额，单位元                           |
| biz_type      | varchar(20)     | 关联业务类型，与业务单据引用和变动类型共同保证记账幂等     |
| biz_ref       | varchar(64)     | 关联业务单据引用或幂等键，同一用户同类业务动作不可重复记账 |
| remark        | varchar(255)    | 业务备注                                                   |
| created_at    | datetime        | 记录创建时间                                               |

## user_db.content_report：内容举报队列表，记录学生举报并按对象聚合累计次数

| 字段              | 类型             | 中文说明                                                              |
|-------------------|------------------|-----------------------------------------------------------------------|
| id                | bigint unsigned  | 举报记录主键                                                          |
| reporter_id       | bigint           | 举报人内部用户主键                                                    |
| target_type       | varchar(24)      | 举报对象类型：COMMENT 评论 / AVATAR 头像 / NICKNAME 昵称               |
| target_id         | varchar(512)     | 被举报对象的公开标识：评论 ID、头像地址或昵称文本，不存内部敏感主键     |
| target_content    | varchar(1000)    | 举报时的内容快照：评论正文、头像地址或昵称文本，对象被编辑删除后仍可受理 |
| target_user_uuid  | varchar(36)      | 被举报内容作者的对外标识；反查失败时为 NULL                            |
| target_user_name  | varchar(128)     | 被举报内容作者的昵称快照，仅用于列表辨认，不作为处置依据                |
| source_window_id  | bigint unsigned  | COMMENT 举报来源讨论所属档口 ID；非评论类或来源反查失败为 NULL          |
| source_restaurant_id | bigint unsigned | COMMENT 举报来源档口所属餐厅 ID，用于食堂经理范围过滤，历史数据为 NULL  |
| report_type       | varchar(32)      | 举报类型：SPAM 垃圾广告 / ABUSE 人身攻击 / OBSCENE 色情低俗 / ADVERTISING 引流广告 / OTHER 其他 |
| reason            | varchar(500)     | 举报人补充说明，可空                                                  |
| status            | varchar(16)      | 受理状态：PENDING 待受理 / PROCESSING 处理中 / RESOLVED 已处置 / REJECTED 已驳回 |
| operator_id       | bigint           | 最后受理处置的管理员内部用户 ID，未处理时为 NULL                       |
| created_at        | datetime         | 举报时间，累计排序的次要键                                            |
| updated_at        | datetime         | 状态变更时间                                                          |

- 唯一键 `uk_content_report_reporter_target(reporter_id, target_type, target_id)`：同一举报人对同一对象只记一次，累计次数由 COUNT(*) 聚合。
- 索引 `idx_content_report_target(target_type, target_id)`、`idx_content_report_status_created(status, created_at)`、`idx_content_report_target_user(target_user_uuid)`、`idx_content_report_source_restaurant(source_restaurant_id, target_type, status)`。
- `source_window_id` 与 `source_restaurant_id` 由用户服务在提交 COMMENT 举报时经评论服务内部接口反查写入，反查失败记 NULL 且不阻断举报受理；来源为空的记录不向食堂经理开放。

## product_db.restaurants：食堂资料表，维护食堂展示信息和启用状态

| 字段            | 类型             | 中文说明                               |
|-----------------|------------------|----------------------------------------|
| restaurant_id   | bigint           | 食堂内部自增主键                       |
| restaurant_code | varchar(32)      | 食堂唯一业务编码                       |
| restaurant_name | varchar(64)      | 食堂名称                               |
| location        | varchar(64)      | 食堂所在区域或位置                     |
| phone           | varchar(20)      | 食堂对外联系电话，不用于用户注册或登录 |
| image_file_key  | char(32)         | 展示图片文件键，空值使用默认图片       |
| notice          | varchar(255)     | 食堂公告内容                           |
| sort_order      | int              | 展示排序，数值越小越靠前               |
| status          | tinyint unsigned | 食堂状态：1启用，0停用                 |
| created_at      | datetime         | 记录创建时间                           |
| updated_at      | datetime         | 记录最后更新时间                       |

## product_db.dining_windows：食堂营业窗口表，保存窗口归属、营业状态和展示资料

| 字段           | 类型             | 中文说明                               |
|----------------|------------------|----------------------------------------|
| window_id      | bigint           | 窗口内部自增主键                       |
| restaurant_id  | bigint           | 所属食堂内部主键，关联食堂记录         |
| window_code    | varchar(32)      | 窗口唯一业务编码                       |
| window_name    | varchar(64)      | 窗口名称                               |
| description    | varchar(500)     | 窗口简介，在点单页图片下方横向滚动展示 |
| location       | varchar(255)     | 窗口所在楼层及具体方位                 |
| image_file_key | char(32)         | 展示图片文件键，空值使用默认图片       |
| status         | tinyint unsigned | 窗口状态：1启用，0停用                 |
| is_open        | tinyint          | 营业标记：1营业中，0暂停营业           |
| sort_order     | int              | 展示排序，数值越小越靠前               |
| created_at     | datetime         | 记录创建时间                           |
| updated_at     | datetime         | 记录最后更新时间                       |

## product_db.product_categories：窗口菜品分类表，分类归属于单个窗口

| 字段          | 类型             | 中文说明                               |
|---------------|------------------|----------------------------------------|
| category_id   | bigint           | 菜品分类内部自增主键                   |
| window_id     | bigint           | 所属窗口内部主键，关联商品服务窗口记录 |
| category_name | varchar(64)      | 窗口内的菜品分类名称                   |
| sort_order    | int              | 展示排序，数值越小越靠前               |
| status        | tinyint unsigned | 分类状态：1启用，0停用                 |
| created_at    | datetime         | 记录创建时间                           |
| updated_at    | datetime         | 记录最后更新时间                       |

## product_db.products：窗口菜品目录表，保存当前售价、分类和上下架状态

| 字段           | 类型             | 中文说明                               |
|----------------|------------------|----------------------------------------|
| product_id     | bigint           | 菜品内部自增主键                       |
| window_id      | bigint           | 所属窗口内部主键，关联商品服务窗口记录 |
| category_id    | bigint           | 所属窗口内的分类主键，空值表示未分类   |
| product_code   | varchar(64)      | 窗口内唯一的菜品业务编码               |
| product_name   | varchar(128)     | 菜品名称                               |
| description    | varchar(500)     | 内容简介或说明                         |
| image_file_key | char(32)         | 展示图片文件键，空值使用默认图片       |
| price          | decimal(10,2)    | 当前菜品单价，单位元                   |
| sale_status    | tinyint unsigned | 菜品售卖状态：1上架，0下架             |
| sort_order     | int              | 展示排序，数值越小越靠前               |
| created_at     | datetime         | 记录创建时间                           |
| updated_at     | datetime         | 记录最后更新时间                       |

## order_db.orders：顾客订单主表，记录订单金额、状态及提交幂等信息

| 字段            | 类型            | 中文说明                                                                                |
|-----------------|-----------------|-----------------------------------------------------------------------------------------|
| order_id        | bigint unsigned | 订单内部自增主键                                                                        |
| order_no        | varchar(32)     | 对外唯一订单号                                                                          |
| user_id         | bigint unsigned | 关联用户内部主键，引用用户服务的用户记录                                                |
| window_id       | bigint unsigned | 所属窗口内部主键，关联商品服务窗口记录                                                  |
| total_amount    | decimal(12,2)   | 服务端核算的订单总金额，单位元                                                          |
| status          | varchar(32)     | 订单状态：待支付、已支付、制作中、待取货、已完成、已取消                                |
| remark          | varchar(255)    | 顾客下单备注                                                                            |
| pickup_code     | varchar(16)     | 订单取餐码                                                                              |
| version         | int unsigned    | 乐观锁版本号，用于并发更新校验                                                          |
| created_at      | datetime(3)     | 记录创建时间                                                                            |
| paid_at         | datetime        | 首次成功支付时间，来源于 `payment_db.payments.success_time`，退款及后续状态变化不得改写 |
| updated_at      | datetime(3)     | 记录最后更新时间                                                                        |
| idempotency_key | varchar(128)    | 顾客提交的下单幂等键，在用户维度唯一                                                    |
| request_hash    | char(64)        | 规范化下单请求的摘要，用于拒绝同一幂等键提交不同内容                                    |

## order_db.order_items：订单菜品明细快照表，保存下单时的菜品名称、单价和数量

| 字段                  | 类型            | 中文说明                               |
|-----------------------|-----------------|----------------------------------------|
| item_id               | bigint          | 订单明细内部自增主键                   |
| order_id              | bigint unsigned | 所属订单主键，关联本库订单表           |
| product_id            | bigint          | 关联菜品内部主键，引用商品服务菜品记录 |
| product_code_snapshot | varchar(64)     | 下单时的菜品业务编码快照               |
| product_name_snapshot | varchar(128)    | 下单时的菜品名称快照                   |
| unit_price_snapshot   | decimal(10,2)   | 下单时的菜品单价快照，单位元           |
| quantity              | int unsigned    | 本次购买的菜品份数                     |
| line_amount           | decimal(12,2)   | 该明细的单价乘数量金额，单位元         |
| created_at            | datetime        | 记录创建时间                           |

## order_db.sales_event_outbox：订单销量事件本地消息表，保障支付销量事件可靠投递

| 字段            | 类型            | 中文说明                                         |
|-----------------|-----------------|--------------------------------------------------|
| event_id        | varchar(80)     | 销量事件唯一标识，用于消息消费幂等               |
| order_id        | bigint unsigned | 已支付订单主键，每个订单仅生成一条销量事件       |
| payload         | json            | 待投递的销量事件JSON载荷，包含订单及菜品销量快照 |
| attempts        | bigint          | 事件投递失败后的累计重试次数                     |
| next_attempt_at | datetime        | 下一次允许尝试投递的时间                         |
| published_at    | datetime        | 事件成功投递时间，空值表示尚未成功投递           |
| last_error      | varchar(200)    | 最近一次投递失败的错误摘要                       |
| created_at      | datetime        | 记录创建时间                                     |

## order_db.undo_log：Seata分布式事务AT模式回滚日志表

| 字段          | 类型         | 中文说明                         |
|---------------|--------------|----------------------------------|
| branch_id     | bigint       | Seata分支事务标识                |
| xid           | varchar(128) | Seata全局事务标识                |
| context       | varchar(128) | 回滚日志序列化方式及扩展上下文   |
| rollback_info | longblob     | 分支事务回滚所需的二进制数据     |
| log_status    | int          | 回滚日志状态：0正常，1防御状态   |
| log_created   | datetime(6)  | 回滚日志创建时间，精确到微秒     |
| log_modified  | datetime(6)  | 回滚日志最后修改时间，精确到微秒 |

## stock_db.undo_log：Seata分布式事务AT模式回滚日志表

| 字段          | 类型         | 中文说明                         |
|---------------|--------------|----------------------------------|
| branch_id     | bigint       | Seata分支事务标识                |
| xid           | varchar(128) | Seata全局事务标识                |
| context       | varchar(128) | 回滚日志序列化方式及扩展上下文   |
| rollback_info | longblob     | 分支事务回滚所需的二进制数据     |
| log_status    | int          | 回滚日志状态：0正常，1防御状态   |
| log_created   | datetime(6)  | 回滚日志创建时间，精确到微秒     |
| log_modified  | datetime(6)  | 回滚日志最后修改时间，精确到微秒 |

## payment_db.payments：订单支付单表，记录支付渠道、处理状态及到账结果

| 字段             | 类型            | 中文说明                                                       |
|------------------|-----------------|----------------------------------------------------------------|
| payment_id       | bigint unsigned | 支付单内部自增主键                                             |
| payment_no       | varchar(32)     | 对外唯一支付单号                                               |
| order_id         | bigint          | 关联订单内部主键，跨服务逻辑关联                               |
| order_no         | varchar(32)     | 创建支付单时的订单号快照                                       |
| user_id          | bigint          | 付款用户内部主键，用于支付归属校验与对账                       |
| channel_code     | varchar(32)     | 支付渠道编码，BALANCE表示账户余额支付                          |
| amount           | decimal(10,2)   | 创建支付单时的应付金额快照，单位元                             |
| paid_amount      | decimal(10,2)   | 支付成功后确认的实际到账金额，单位元                           |
| channel_trade_no | varchar(64)     | 支付渠道返回的交易流水号                                       |
| status           | varchar(16)     | 支付单状态：CREATED已创建、SUCCESS成功、FAILED失败、CLOSED关闭 |
| fail_reason      | varchar(255)    | 支付失败原因或异常备注                                         |
| notify_count     | int             | 累计收到的支付回调次数                                         |
| last_notify_at   | datetime        | 最近一次收到支付回调的时间                                     |
| success_time     | datetime        | 支付成功确认时间                                               |
| active_flag      | tinyint         | 进行中支付单标记，用于约束同一订单至多一个已创建支付单         |
| created_at       | datetime        | 记录创建时间                                                   |
| updated_at       | datetime        | 记录最后更新时间                                               |

## stock_db.stock：窗口菜品库存主表，数据库数量为库存事实来源

| 字段          | 类型            | 中文说明                                 |
|---------------|-----------------|------------------------------------------|
| stock_id      | bigint unsigned | 库存记录内部自增主键                     |
| window_id     | bigint unsigned | 所属窗口内部主键，关联商品服务窗口记录   |
| product_id    | bigint unsigned | 关联菜品内部主键，引用商品服务菜品记录   |
| total_qty     | int             | 库存初始或调整后的总量基线，用于库存对账 |
| available_qty | int             | 当前可售库存份数，以数据库记录为准       |
| version       | int             | 乐观锁版本号，用于并发更新校验           |
| is_deleted    | tinyint         | 逻辑删除标记：0正常，1已删除             |
| created_at    | datetime        | 记录创建时间                             |
| updated_at    | datetime        | 记录最后更新时间                         |

## stock_db.stock_flow：窗口菜品库存变动流水表，记录扣减、回补及调整并保证业务幂等

| 字段        | 类型            | 中文说明                                                                        |
|-------------|-----------------|---------------------------------------------------------------------------------|
| flow_id     | bigint unsigned | 库存变动流水内部自增主键                                                        |
| biz_type    | varchar(32)     | 库存业务类型：ORDER_DEDUCT下单扣减、ORDER_RESTORE取消回补、ADMIN_ADJUST管理调整 |
| biz_ref     | varchar(64)     | 关联业务单据引用，与业务类型及库存记录共同保证幂等                              |
| stock_id    | bigint unsigned | 关联库存主表记录主键                                                            |
| window_id   | bigint unsigned | 所属窗口内部主键，关联商品服务窗口记录                                          |
| product_id  | bigint unsigned | 关联菜品内部主键，引用商品服务菜品记录                                          |
| change_qty  | int             | 库存变动份数，扣减为负数，回补为正数                                            |
| before_qty  | int             | 本次变动之前的可售库存份数                                                      |
| after_qty   | int             | 本次变动之后的可售库存份数                                                      |
| operator_id | bigint unsigned | 操作用户内部主键，系统自动触发时可为空                                          |
| remark      | varchar(255)    | 业务备注                                                                        |
| created_at  | datetime        | 记录创建时间                                                                    |

## file_db.file_objects：上传文件对象元数据表，记录存储位置、归属及文件校验信息

| 字段          | 类型            | 中文说明                                                                                                                  |
|---------------|-----------------|---------------------------------------------------------------------------------------------------------------------------|
| file_id       | bigint unsigned | 文件记录内部自增主键                                                                                                      |
| file_key      | char(32)        | 对外唯一文件键，为去除连接符的UUID，不暴露内部主键                                                                        |
| biz_type      | varchar(32)     | 文件业务类型：AVATAR头像、WINDOW_IMAGE窗口图、PRODUCT_IMAGE菜品图、RESTAURANT_IMAGE食堂图、COMMENT_IMAGE评价图、OTHER其他 |
| biz_ref       | bigint unsigned | 文件关联业务记录的内部主键，尚未绑定时可为空                                                                              |
| storage_type  | varchar(16)     | 文件存储介质：LOCAL本地、MINIO或S3对象存储                                                                                |
| object_key    | varchar(512)    | 存储介质中的相对路径，由服务端生成                                                                                        |
| original_name | varchar(255)    | 上传时的原始文件名，仅作展示，不参与存储路径拼接                                                                          |
| file_ext      | varchar(16)     | 规范化的小写文件扩展名，须通过白名单校验                                                                                  |
| content_type  | varchar(128)    | 通过文件内容校验确定的媒体类型                                                                                            |
| file_size     | bigint unsigned | 文件大小，单位字节                                                                                                        |
| sha256        | char(64)        | 文件内容的SHA256摘要，用于去重及完整性校验                                                                                |
| uploader_id   | bigint unsigned | 上传用户的内部主键，关联用户服务记录                                                                                      |
| is_deleted    | tinyint         | 逻辑删除标记：0正常，1已删除                                                                                              |
| created_at    | datetime        | 记录创建时间                                                                                                              |
| updated_at    | datetime        | 记录最后更新时间                                                                                                          |

## 待部署的图片引用变更（2026-10-28）

上方图片 URL 列仍对应现有运行数据库。源码已改为 users.avatar_file_key 及
restaurants/dining_windows/products.image_file_key，列定义为 CHAR (32) ASCII、可为空；评论 Mongo 文档改为
imageFileKeys。用户要求暂不停止服务或执行图片迁移，故不能把新源码直接连接旧图片列。迁移工具及执行顺序见 [图片文件键迁移](migrations/IMAGE_FILE_KEYS.md)。

同日已创建 comment_db.comments、comment_rating_stats、comment_rating_outbox 及 product_db.product_rating_stats，中文字段说明以
comment_db/V1 和 product_db/V8 建表脚本为准。

2026-10-28 后续执行更新：图片字段迁移已获授权并执行完成，上方字段已更新为当前实际结构；先前“待部署”段落仅为历史状态，迁移结果以
migrations/IMAGE_FILE_KEYS.md 为准。

## statistics_db.statistics_sales_events：统计服务的已支付订单事实表

| 字段          | 类型              | 中文说明                                                                |
|---------------|-------------------|-------------------------------------------------------------------------|
| event_id      | varchar(80)       | 稳定销量事件键，格式为 `order-paid-sales:{orderId}`，用于跨消息重投幂等 |
| order_id      | bigint unsigned   | 来源订单主键；唯一索引保证每笔订单只进入销量事实一次                    |
| window_id     | bigint unsigned   | 下单时所属窗口主键快照，不依赖商品目录当前归属                          |
| paid_at       | datetime          | 订单首次支付成功时间，决定自然月归属                                    |
| event_version | smallint unsigned | 消息契约版本，用于兼容 V1 ID-only 与 V2 快照事件                        |
| created_at    | datetime          | 统计服务首次接收并保存该支付事实的时间                                  |

## statistics_db.statistics_sales_event_items：已支付订单菜品明细事实

| 字段         | 类型            | 中文说明                                         |
|--------------|-----------------|--------------------------------------------------|
| event_id     | varchar(80)     | 所属支付事实事件键，关联同库事件头               |
| item_id      | bigint unsigned | 原订单明细主键快照，用于识别重复行及比较最新菜名 |
| product_id   | bigint unsigned | 下单时菜品主键快照                               |
| product_name | varchar(255)    | 下单时菜品名称快照，不随商品改名追溯修改         |
| quantity     | int unsigned    | 下单时购买原始份数；退款不会减少该值             |

## statistics_db.statistics_sales_window_totals：窗口累计、月度与周度销量汇总

| 字段          | 类型            | 中文说明                                       |
|---------------|-----------------|------------------------------------------------|
| period_type   | varchar(8)      | 汇总周期类型：ALL累计、MONTH自然月、WEEK自然周            |
| period_key    | varchar(10)     | ALL 使用 `ALLTIME`；MONTH 使用 `YYYY-MM`；WEEK 使用 `YYYY-Www`（ISO 自然周） |
| window_id     | bigint unsigned | 下单窗口主键                                   |
| paid_quantity | bigint unsigned | 成功支付订单中的原始购买总份数，不扣退款       |
| updated_at    | datetime        | 汇总最后更新时刻                               |

## statistics_db.statistics_sales_product_totals：窗口内菜品累计、月度与周度销量汇总

| 字段           | 类型            | 中文说明                                                 |
|----------------|-----------------|----------------------------------------------------------|
| period_type    | varchar(8)      | 汇总周期类型：ALL累计、MONTH自然月、WEEK自然周              |
| period_key     | varchar(10)     | ALL 使用 `ALLTIME`；MONTH 使用 `YYYY-MM`；WEEK 使用 `YYYY-Www`（ISO 自然周） |
| window_id      | bigint unsigned | 下单窗口主键；不同窗口的同一菜品编号分别统计             |
| product_id     | bigint unsigned | 下单菜品主键                                             |
| product_name   | varchar(255)    | 最近支付订单明细中的菜品名称，供排行榜直接展示           |
| latest_item_id | bigint unsigned | 上述名称来源的最大订单明细主键，用来避免乱序消息回退名称 |
| paid_quantity  | bigint unsigned | 成功支付订单的原始购买总份数，不扣退款                   |
| updated_at     | datetime        | 汇总最后更新时刻                                         |

## statistics_db.statistics_sales_projection_meta：读模型缓存版本

| 字段          | 类型             | 中文说明                                                         |
|---------------|------------------|------------------------------------------------------------------|
| projection_id | tinyint unsigned | 固定单行主键，当前使用 1                                         |
| version       | bigint unsigned  | MySQL 汇总每新增一笔支付事件后递增，用于判断 Redis ZSet 是否落后 |
| updated_at    | datetime         | 投影版本最后更新时刻                                             |

## statistics_db.statistics_preagg_sales：支付与退款日/月预聚合表（V6，P3）

派生自统计事实表，可重建；只物化已结束的自然日/自然月，当天数据走事实表实时聚合。

| 字段               | 类型            | 中文说明                                                                 |
|--------------------|-----------------|--------------------------------------------------------------------------|
| period_type        | varchar(8)      | 聚合周期：`DAY` 自然日、`MONTH` 自然月                                   |
| period_key         | varchar(10)     | 周期键：`DAY` 为 `YYYY-MM-DD`，`MONTH` 为 `YYYY-MM`                      |
| window_id          | bigint unsigned | 档口主键快照                                                             |
| order_count        | bigint unsigned | 周期内已支付订单数（首次支付时间归属）                                   |
| gross_amount       | decimal(14,2)   | 周期内已支付订单应付金额合计，退款不冲减                                 |
| paid_quantity      | bigint unsigned | 周期内已支付原始购买份数，退款不冲减                                     |
| refund_amount      | decimal(14,2)   | 周期内完成退款的金额合计（退款完成时间归属）                             |
| refund_order_count | bigint unsigned | 周期内发生退款的订单数，仅周期内按订单去重，跨周期不可直接累加           |
| updated_at         | datetime        | 预聚合行最后物化时间                                                     |

主键 `(period_type, period_key, window_id)`；索引 `idx_preagg_sales_window(period_type, window_id, period_key)`。

## statistics_db.statistics_preagg_hourly：时段分布日/月预聚合表（V6，P3）

| 字段          | 类型              | 中文说明                                             |
|---------------|-------------------|------------------------------------------------------|
| period_type   | varchar(8)        | 聚合周期：`DAY` / `MONTH`                            |
| period_key    | varchar(10)       | 周期键：`YYYY-MM-DD` / `YYYY-MM`                     |
| window_id     | bigint unsigned   | 档口主键快照                                         |
| stat_hour     | tinyint unsigned  | 支付时间所在小时（0-23，按 UTC+8 会话时区解释）      |
| order_count   | bigint unsigned   | 该小时已支付订单数                                   |
| gross_amount  | decimal(14,2)     | 该小时应付金额合计，退款不冲减                       |
| paid_quantity | bigint unsigned   | 该小时原始购买份数，退款不冲减                       |
| updated_at    | datetime          | 预聚合行最后物化时间                                 |

主键 `(period_type, period_key, window_id, stat_hour)`；索引 `idx_preagg_hourly_period(period_type, period_key, stat_hour)`。

## statistics_db.statistics_preagg_product：菜品排行日/月预聚合表（V6，P3）

| 字段                 | 类型            | 中文说明                                                             |
|----------------------|-----------------|----------------------------------------------------------------------|
| period_type          | varchar(8)      | 聚合周期：`DAY` / `MONTH`                                            |
| period_key           | varchar(10)     | 周期键：`YYYY-MM-DD` / `YYYY-MM`                                     |
| window_id            | bigint unsigned | 档口主键快照                                                         |
| product_id           | bigint unsigned | 菜品主键快照                                                         |
| paid_quantity        | bigint unsigned | 周期内该菜品原始购买份数，退款不冲减                                 |
| gross_amount         | decimal(14,2)   | 周期内明细行金额合计，仅累计非空 `line_amount`                       |
| missing_amount_items | bigint unsigned | 周期内缺少行金额的明细条数，用于判定 `amountComplete`                |
| product_name         | varchar(255)    | 周期内最近一次支付明细的菜品名称快照                                 |
| latest_item_id       | bigint unsigned | 最近一次名称快照对应的订单明细主键                                   |
| latest_paid_at       | datetime        | 周期内最近一笔支付时间，跨周期合并名称时按它排序                     |
| updated_at           | datetime        | 预聚合行最后物化时间                                                 |

主键 `(period_type, period_key, window_id, product_id)`；索引 `idx_preagg_product_period(period_type, period_key, window_id)`。

## statistics_db.statistics_preagg_channel：支付渠道分布日/月预聚合表（V6，P3）

| 字段          | 类型            | 中文说明                                             |
|---------------|-----------------|------------------------------------------------------|
| period_type   | varchar(8)      | 聚合周期：`DAY` / `MONTH`                            |
| period_key    | varchar(10)     | 周期键：`YYYY-MM-DD` / `YYYY-MM`                     |
| window_id     | bigint unsigned | 档口主键快照                                         |
| channel_code  | varchar(32)     | 支付渠道编码，空值统一归入 `UNKNOWN`                 |
| order_count   | bigint unsigned | 该渠道已支付订单数                                   |
| gross_amount  | decimal(14,2)   | 该渠道应付金额合计，退款不冲减                       |
| paid_quantity | bigint unsigned | 该渠道原始购买份数，退款不冲减                       |
| updated_at    | datetime        | 预聚合行最后物化时间                                 |

主键 `(period_type, period_key, window_id, channel_code)`；索引 `idx_preagg_channel_period(period_type, period_key, channel_code)`。

## statistics_db.statistics_preagg_meta：预聚合物化元数据（V6，P3）

| 字段                    | 类型             | 中文说明                                                           |
|-------------------------|------------------|--------------------------------------------------------------------|
| meta_id                 | tinyint unsigned | 固定单行主键，当前值为 1                                           |
| first_materialized_date | date             | 已完整物化的最早自然日（含）；无已结束事实日时为空                 |
| last_materialized_date  | date             | 已完整物化的最晚自然日（含）；只推进到已结束的自然日               |
| version                 | bigint unsigned  | 每次物化/重建/修复后递增，用于报表缓存失效                         |
| last_reconciled_at      | datetime         | 最近一次与事实表对账时间                                           |
| last_diff_count         | int unsigned     | 最近一次对账发现的差异项数                                         |
| updated_at              | datetime         | 元数据最后变更时间                                                 |

> 上述表结构以 `docs/database/migrations/statistics_db/V6__create_preaggregation_tables.sql` 为准；
> V4/V5 对 `statistics_sales_events` 追加的 `channel_code`/`line_amount` 及 `statistics_refund_events` 表见对应迁移脚本与 `statistics-service/README.md`。

## statistics_db.statistics_favorite_states：菜品收藏当前状态投影（V8，2026-12-30）

用于学生端收藏总榜「当前净收藏人数」；仅记录 `PRODUCT` 菜品收藏，不保存明文用户编号。

| 字段           | 类型            | 中文说明                                                                 |
|----------------|-----------------|--------------------------------------------------------------------------|
| product_id     | bigint unsigned | 菜品编号（仅 PRODUCT 收藏，不含窗口收藏）                                |
| user_hash      | char(64)        | HMAC-SHA256 去重用户哈希，不保存明文用户编号                             |
| source_version | bigint unsigned | 来源 outbox 自增编号；历史快照无事件时可为 0                             |
| active         | tinyint(1)      | 当前是否仍收藏：1 收藏、0 已取消（保留取消墓碑防乱序复活）               |
| changed_at     | datetime(3)     | 最近一次状态变更业务时间，按 UTC+8 解释                                  |
| created_at     | datetime        | 统计库首次记录该关系时间                                                 |
| updated_at     | datetime        | 统计行最后更新时间                                                       |

主键 `(product_id, user_hash)`；索引 `idx_fav_state_active_product(active, product_id)`。版本条件 upsert 仅在 `VALUES(source_version) > source_version` 时覆盖状态。

## statistics_db.statistics_favorite_events：收藏/取消事件事实（V8，2026-12-30）

用于收藏月榜/周榜「当期新增收藏去重人数」；只追加不更新。

| 字段           | 类型            | 中文说明                                                               |
|----------------|-----------------|------------------------------------------------------------------------|
| event_id       | varchar(40)     | 稳定收藏事件键，格式 `favorite:{outbox自增id}`                         |
| source_version | bigint unsigned | outbox 自增编号，作为状态更新数值版本                                  |
| product_id     | bigint unsigned | 被收藏菜品编号，仅记录 PRODUCT 类型                                    |
| user_hash      | char(64)        | HMAC-SHA256 去重用户哈希                                               |
| active         | tinyint(1)      | 本次事件动作：1 收藏、0 取消；月/周新增只统计 active=1                 |
| changed_at     | datetime(3)     | 用户库发件箱记录的业务变更时间，UTC+8                                  |
| created_at     | datetime        | 统计服务落库时间                                                       |

主键 `event_id`；唯一键 `uk_fav_event_version(source_version)`；索引 `idx_fav_event_window(active, changed_at, product_id)`。

## statistics_db.statistics_favorite_backfill_meta：收藏榜回填进度元数据（V8，2026-12-30）

| 字段                  | 类型             | 中文说明                                                                 |
|-----------------------|------------------|--------------------------------------------------------------------------|
| meta_id               | tinyint unsigned | 固定单行主键，值为 1                                                     |
| last_event_id         | bigint unsigned  | 已从 outbox 回放到的事件自增编号上界                                     |
| snapshot_completed    | tinyint(1)       | 当前有效收藏快照是否已补齐（用于老收藏 sourceVersion=0）                 |
| backfill_completed_at | datetime         | 首次全量回填完成时间，空表示尚未完成                                     |
| updated_at            | datetime         | 元数据更新时间                                                           |

> 收藏榜三张表结构以 `docs/database/migrations/statistics_db/V8__create_favorite_ranking_tables.sql` 为准；
> 消费、回填与接口口径见 `docs/services/statistics/FAVORITE_RANKING.md`。
