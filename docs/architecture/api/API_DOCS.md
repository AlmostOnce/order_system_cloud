# 接口文档（OpenAPI / Swagger）使用说明

本项目已集成 springdoc-openapi（`2.9.1`），接口文档与代码同源：改动 Controller 后文档自动更新，不会再与代码脱节。本文说明入口、用法与开关。

## 一、访问入口

| 入口         | 地址                                          | 说明                                                             |
|--------------|-----------------------------------------------|------------------------------------------------------------------|
| 网关聚合入口 | `http://localhost:9090/swagger-ui/index.html` | 一个页面查看已配置的服务，右上角下拉框切换分组                   |
| 认证服务     | `http://localhost:9094/swagger-ui/index.html` | 直连查看                                                         |
| 订单服务     | `http://localhost:9091/swagger-ui/index.html` | 直连查看                                                         |
| 用户服务     | `http://localhost:9092/swagger-ui/index.html` | 直连查看                                                         |
| 商品服务     | `http://localhost:9093/swagger-ui/index.html` | 直连查看                                                         |
| 支付服务     | `http://localhost:9101/swagger-ui/index.html` | 直连查看                                                         |
| 购物车服务   | `http://localhost:9103/swagger-ui/index.html` | 七个业务接口：增删改查、核价与下单后快照清理，示例见 CART_API.md |
| 优惠券服务   | `http://localhost:9113/swagger-ui/index.html` | 学生领券、我的券、平台券管理；代码端口配置完成后可直连           |

2026-10-17 新增购物车 Swagger 分组。本优惠券实现新增 `/api/coupons/v3/api-docs` 文档路由和聚合项；仓库 Nacos
配置尚需按当前环境发布，旧静态 Postman 导出不包含优惠券服务，联调时请从运行中的网关实时导出。

> 无论从聚合页还是直连页点 "Try it out"，请求都会发往网关 `http://localhost:9090`（由 `springdoc.gateway-base-url` +
> `springdoc.gateway-path` 决定），因此调用前需保证网关已启动。

## 二、鉴权

- 需登录的业务接口都要求请求头 `Authorization: Bearer <Access Token>`。
- 在 Swagger UI 右上角点 **Authorize**，填入登录接口返回的 Access Token（ **不要**手写 `Bearer` 前缀，UI 会自动补）。
- 免登录接口：`/api/auth/login`、`/api/auth/register`、`/api/auth/refresh`。

## 三、导入 Postman

仓库已放好可直接导入的文件（Postman 原生支持导入 OpenAPI 3）：

- [order-system-cloud.gateway.openapi.json](file:///e:/order_system_cloud/docs/postman/order-system-cloud.gateway.openapi.json)：
  **推荐**。5 个服务合并为一份，`baseUrl` 已设为 `http://localhost:9090`，接口按「服务 · 分组」归档，覆盖全部经网关可访问的对外接口。
-
单服务文件（[auth-service](file:///e:/order_system_cloud/docs/postman/auth-service.openapi.json) / [user-service](file:///e:/order_system_cloud/docs/postman/user-service.openapi.json) / [order-service](file:///e:/order_system_cloud/docs/postman/order-service.openapi.json) / [product-service](file:///e:/order_system_cloud/docs/postman/product-service.openapi.json) / [payment-service](file:///e:/order_system_cloud/docs/postman/payment-service.openapi.json)
的 `.openapi.json`）：保留该服务 **全部**接口（含 `/internal/**`、`/mock/**`），供直连其端口调试。

导入方式：Postman → **Import** → 选择上述 JSON。导入后先调「认证服务 · 认证接口」的登录接口获取 Access Token，填到集合
Authorization 的 Bearer 中。

也可以实时导出：打开 `http://localhost:9090/api/{svc}/v3/api-docs`（`{svc}` 取 `auth` / `users` / `orders` / `products` /
`payments` / `coupons`）保存 JSON；或直连 `http://localhost:{port}/v3/api-docs`。

> 地址约定：网关路由使用 `StripPrefix=1`，只剥离 `/api` 一段，因此对外地址 = `http://localhost:9090/api` + 各服务自身路径。例如学生优惠券的
> `/coupons/claimable` 对外为 `http://localhost:9090/api/coupons/claimable`。

优惠券学生接口仅允许 CUSTOMER；`/coupons/admin/templates/**` 还要求 GENERAL_MANAGER 及平台数据范围。`/internal/coupons/**`
使用服务间共享令牌，不配置网关业务路由。

## 四、开关

文档能力默认开启。生产环境通过环境变量关闭：

```bash
SWAGGER_ENABLED=false
```

关闭后 `/v3/api-docs` 与 `/swagger-ui/**` 返回 404。该开关对各业务服务与网关同时生效，无需改代码。

## 五、为什么 `/internal/**`、`/mock/**` 不在网关文档里

`/internal/**`（服务间内部调用）与 `/mock/**`（模拟收银台，仅 dev）只允许直连对应服务端口访问：网关 **没有**
为它们配置路由，聚合文档的分组里也不含它们。

需要查看或调试时：

- 直连服务端口，如 `http://localhost:9101/swagger-ui/index.html`，可看到"内部接口（服务间调用）"分组；
- 内部接口还需携带共享密钥请求头 `X-Internal-Token`。

## 六、实现位置

-
共享文档配置：[OpenApiDocumentationConfig.java](file:///e:/order_system_cloud/common-web/src/main/java/com/hbue/ordering/common/web/docs/OpenApiDocumentationConfig.java)
- 网关文档路由：Nacos 配置 `gateway-service.yaml`
  （仓库镜像 [gateway-service.yaml](file:///e:/order_system_cloud/docs/nacos/gateway-service.yaml)）
- 网关聚合列表：[application.yml](file:///e:/order_system_cloud/gateway-service/src/main/resources/application.yml) 的
  `springdoc.swagger-ui.urls`
- 版本管理：[pom.xml](file:///e:/order_system_cloud/pom.xml) 的 `springdoc-openapi-bom`

## 菜品规格管理与核价（2026-11-17）

规格由独立Vue管理端消费，uni-app只做学生选择。以下路径为商品服务路径；经Gateway调用管理接口时在前面加 `/api`。

| 方法与路径                                                | 权限及行为                                                                   |
|-----------------------------------------------------------|------------------------------------------------------------------------------|
| `GET /products/admin/products/{productId}/specifications` | `STALL_MANAGER/RESTAURANT_MANAGER` JWT；校验所属窗口数据范围，返回启用组数组 |
| `PUT /products/admin/products/{productId}/specifications` | 同上；请求包含完整 `groups` 数组，省略的原配置软停用，空数组清除全部         |
| `GET /products/windows/{windowId}/menu`                   | 原学生菜单权限；每个菜品新增 `specificationGroups` 数组，无规格为 `[]`       |
| `POST /internal/products/quote`                           | 沿用CUSTOMER JWT透传鉴权；支持同菜多规格逐行核价，不接受客户端金额           |

管理PUT示例（Postman的Bearer Token使用有该窗口权限的店主/餐厅经理JWT）：

```http
PUT {{gatewayBaseUrl}}/api/products/admin/products/101/specifications
Authorization: Bearer {{managerAccessToken}}
Content-Type: application/json

{
  "groups": [
    {
      "name": "份量",
      "required": true,
      "sortOrder": 0,
      "options": [
        { "name": "标准份", "additionalPrice": 0.00, "sortOrder": 0 },
        { "name": "大份", "additionalPrice": 3.00, "sortOrder": 1 }
      ]
    }
  ]
}
```

GET/PUT成功时 `data` 为如下数组（示例编号以实际返回值为准）；编辑时必须带回已有的 `groupId` 与 `optionId`
，无编号代表新建，不接受跨商品或跨组编号：

```json
[
  {
    "groupId": 11,
    "name": "份量",
    "required": true,
    "sortOrder": 0,
    "options": [
      { "optionId": 21, "name": "标准份", "additionalPrice": 0.00, "sortOrder": 0 },
      { "optionId": 22, "name": "大份", "additionalPrice": 3.00, "sortOrder": 1 }
    ]
  }
]
```

组数最多10，每组1至20项；名称非空且最多50字符，同菜组名、同组选项名唯一。排序非负，选项加价非负、最多8位整数与2位小数；必选组至少含一个零加价选项。校验失败返回400，启用名称数据库唯一键冲突返回409，数据范围越权返回403。清除配置使用
`{ "groups": [] }`，不物理删除记录。

内部核价Postman请求体示例（请求头使用原调用链透传的CUSTOMER Bearer JWT；该路径不经Gateway公开）：

```json
{
  "windowId": 3,
  "items": [
    { "productId": 101, "selectedOptionIds": [22] },
    { "productId": 101, "selectedOptionIds": [21] }
  ]
}
```

单行响应含 `productId/productCode/productName/price/selectionKey/selectedOptionIds/specificationText`。例如基础价12元、大份加3元返回
`price:15.00`、`selectionKey:"22"`、`selectedOptionIds:[22]`、`specificationText:"份量：大份"`。无选择返回 `base/[]/""`
。同菜不同组合允许分行，同菜同组合重复、重复选项、跨菜品选项、已停用选项、同组选两项和缺失必选组均返回400；规格错误整体拒绝，不自动代选。窗口停用返回
`windowActive:false`；不可售菜品沿用原核价协议，从 `products` 结果中省略。

兼容旧请求 `{ "windowId": 3, "productIds": [101] }`
，其语义为无规格选择；新增必选规格后旧请求会因缺少选择被拒绝。新旧字段只能提交一个非空列表，每次最多100行，选择ID最多10个，服务端排序ID后用短横线生成稳定键。所有金额来自商品服务数据库，菜单只供预览，订单应保存规格文字和价格快照。

## 管理端账号目录与数据范围候选（2026-11-28）

新增前已核对：现有 `/api/users/{userUuid}/role`、`/status`、`/scopes` 只接受已知道用户 UUID，
没有任何账号列表或检索能力；本组接口补齐“先找到用户再操作”的前置步骤，不重复既有写接口。
经 Gateway 调用时，路径前加 `/api`。

| 方法与路径 | 权限及行为 |
| --- | --- |
| `GET /users/admin/directory?keyword&roleCode&status&cursor&size` | 仅 `SYSTEM_ADMIN`；按用户名/邮箱/完整用户号模糊检索，可按角色、状态过滤，游标分页 |
| `GET /users/admin/scope-candidates?keyword&cursor&size` | `RESTAURANT_MANAGER`、`GENERAL_MANAGER`；总经理检索全平台，经理只检索已在本餐厅或其档口范围内的账号 |
| `GET /internal/windows/ids?restaurantIds=1,2` | 内部共享密钥；仅供 user-service 把经理的餐厅范围展开为档口集合，不经 Gateway 公开 |

分页响应统一为：

```json
{
  "items": [
    {
      "userUuid": "9f1c...",
      "userNo": "1234567890",
      "username": "档口小李",
      "roleCode": "STALL_MANAGER",
      "status": 1,
      "email": "li***@example.com",
      "emailVerified": true,
      "createdAt": "2026-11-01T09:30:00"
    }
  ],
  "nextCursor": "1024",
  "hasMore": true
}
```

约定：

- `size` 默认 20，服务端限制在 1～50；`cursor` 只接受上一页 `nextCursor` 的十进制字符串，非法游标返回 400。
- 切换 `keyword`、`roleCode`、`status` 后必须丢弃旧游标并从第一页重新读取。
- 邮箱始终脱敏返回；系统管理员需要完整邮箱时应走账号本人流程，不在管理目录暴露。
- 角色编码只接受 `RoleCode` 中的值，非法值返回 400。
- 经理的候选口径为“已持有本餐厅（含展开后的档口）范围”，避免借检索枚举全平台账号；首次给新员工授予范围由总经理完成。
- product-service 不可用时候选接口返回 503，不返回未经范围收敛的数据。

## 订单队列与经营报表（2026-11-30）

订单队列由订单服务提供；销售流水与营业额统计统一由统计服务负责，订单服务只发布已支付事实。
统计库 `statistics_sales_events` 已通过 V3 迁移增加 `payable_amount` 金额快照，并从订单库回填历史数据，
因此经营报表在统计服务按本地事实聚合，不再跨库读取订单表。

| 方法与路径 | 权限及行为 |
| --- | --- |
| `GET /orders/admin/queue?windowId&status&cursor&limit` | `STALL_MANAGER`、`RESTAURANT_MANAGER`；按档口游标分页，档口必须在其数据范围内 |
| `GET /statistics/admin/sales-report?windowId&restaurantId&bucket&from&to` | `STALL_MANAGER`、`RESTAURANT_MANAGER`、`GENERAL_MANAGER`；统计服务按范围聚合已支付事实 |

队列状态取值：`all`、`active`、`paid`、`preparing`、`waiting`、`completed`、`cancelled`，
对应服务端白名单映射，未知值返回 400。`limit` 默认 20、上限 50；`cursor` 必须是该档口
订单主键的十进制字符串，否则返回 400 或 404。

报表约定：

- `from`、`to` 使用 ISO 日期时间，区间为左闭右开；`to` 必须晚于 `from`。
- 跨度上限随趋势粒度 `bucket` 分级，超出返回 400：

  | `bucket` | 时间键格式 | 上限 | 最多点数 |
  | --- | --- | --- | --- |
  | `HOUR` | `2026-11-30 09` | 7 天 | 168 |
  | `DAY` | `2026-11-30` | 92 天 | 92 |
  | `WEEK` | `2026-W49` | 366 天 | 53 |
  | `MONTH` | `2026-11` | 1096 天 | 36 |
  | `YEAR` | `2026` | 3650 天 | 10 |

  上限按响应的趋势点数统筹，所以经营统计页的日、周、月、季度、年五种视图都是一次请求。
- `bucket` 缺省为 `DAY`，大小写不敏感，其他值返回 400。
- `compare` 让服务端在同一响应里附带对比基期：`PREVIOUS` 取等长的上一个周期（如本月 1–15 日
  对应上月 1–15 日），`YEAR` 取去年同期，`BOTH` 两者都要，`NONE` 或不传表示不返回对比。
  基期复用同一档口范围与同一聚合口径，结果放在 `comparisons` 数组中，字段与主报表一致。
- `restaurantId` 通过档口归属收窄范围；食堂不在账号范围内时返回 404，不泄露其他范围的信息。
- 统计口径以首次支付时间 `paid_at` 落入区间为准，退款不冲减销售额与份数。
- `windowId` 可省略：省略时全平台范围统计全部档口，餐厅范围展开为下属档口，档口范围只统计直接授权档口。
- 指定 `windowId` 但不在操作者范围时返回 404，不区分“无权限”与“不存在”。
- 金额、订单数、份数与客单价均由统计服务聚合；前端只做展示，不得用订单明细重算。
- 统计服务无法确认数据范围时返回 503，不返回未经范围收敛的数据。
- 档口名称批量补全失败时返回 `windowName: null`，不影响金额数据。

```json
{
  "from": "2026-11-01T00:00:00",
  "to": "2026-11-08T00:00:00",
  "windowId": 9,
  "orderCount": 128,
  "grossAmount": 4623.50,
  "averageOrderAmount": 36.12,
  "paidQuantity": 271,
  "windows": [
    {
      "windowId": 9,
      "windowName": "三楼自选窗口",
      "orderCount": 128,
      "grossAmount": 4623.50,
      "paidQuantity": 271
    }
  ]
}
```

内部接口 `GET /internal/windows/ids?restaurantIds=1,2` 同时服务于账号范围候选与经营报表的
餐厅范围展开，只返回档口主键，必须携带 `X-Internal-Token`。

## 管理端系统日志与审计上报（2026-11-30，2026-12-01 拆分至 audit-service）

审计流水存放于独立库 `audit_db.management_audit_log`，由 `audit-service` 统一写入与查询；
各业务服务只负责产生事件，不直连该库。审计的消费与查询已从 `statistics-service` 拆出，
`statistics-service` 只剩 `statistics_db` 一个数据源。

| 方法与路径 | 权限及行为 |
| --- | --- |
| `GET /api/audit/admin/logs?from&to&actorUserId&action&targetType&targetId&outcome&keyword&page&size` | 仅 `SYSTEM_ADMIN`；按发生时间倒序分页，`size` 默认 20、上限 200；网关剥掉 `/api` 后转发到 `audit-service` 的 `/audit/admin/logs` |

没有外部可见的写入接口：审计事件只从 `audit-events-v1` 主题进来，生产侧是本平台各服务，
消费侧只有 `audit-service`（消费组 `audit-v1`）。

写入链路：

1. 管理端写接口标注 `@Audited(action, targetType, targetId)`，由 `AuditAspect` 自动采集操作者
   （`SecurityContextHolder` 中的 JWT subject）、成功/失败、错误码、请求标识、IP 与 User-Agent；
   注解表达不了的场景（跨方法状态迁移、失败补记）仍可直接调 `ManagementAuditLogger.record(...)`。
2. 同一次调用写两路：`AUDIT` 日志通道（logback 分流到 `logs/audit/<服务名>-audit.log`），
   以及交给 `AuditPublisher` 发到 `auditEvents-out-0` 输出绑定（RocketMQ，主题 `audit-events-v1`）。
3. `audit-service` 的 `auditLogIngest` 消费后写 `audit_db`；写库失败异常交回 Binder，
   由 Broker 重投，重复消息靠 `event_id` 唯一索引跳过。
4. 投递失败不重试、不落兜底文件：`AUDIT` 通道会写一条 `audit-undelivered {事件JSON}` 保留完整事实，
   运维告警单独走 `AUDIT_TRANSPORT` 通道。

约定：

- `from`、`to` 使用 ISO 日期时间，`from` 含、`to` 不含；均可省略。
- `outcome` 只接受 `SUCCESS` / `FAILURE`，其他值返回空结果而非报错。
- `keyword` 在 `action`、`service_name`、`target_type`、`target_id`、`actor_role` 上做模糊匹配，
  输入里的 `%` 与 `_` 会被转义，不会被当成通配符。
- 幂等键是 `event_id`，重复投递命中唯一索引后静默跳过，不会覆盖既有行的任何字段。
- 接口与数据库账号都没有修改、删除能力；`audit_writer` 只授 `INSERT` / `SELECT`。
- 审计查询不对总经理开放。若需要「本档口被谁改过」这类窄口径视图，应另建业务变更记录，
  不要放宽本接口。

响应示例：

```json
{
  "records": [
    {
      "auditId": 128,
      "eventId": "user-service:5f3a1c7e-...",
      "requestId": "b2d9f0c4a1e84b7c",
      "occurredAt": "2026-11-30T17:12:41.882",
      "serviceName": "user-service",
      "actorUserId": 3,
      "actorRole": "SYSTEM_ADMIN",
      "action": "USER_ROLE_CHANGE",
      "targetType": "USER",
      "targetId": "12",
      "outcome": "SUCCESS",
      "errorCode": null,
      "beforeState": "{\"roleCode\":\"CUSTOMER\"}",
      "afterState": "{\"roleCode\":\"RESTAURANT_MANAGER\"}",
      "clientIp": "10.20.3.51",
      "userAgent": "Mozilla/5.0 ..."
    }
  ],
  "total": 431,
  "page": 1,
  "size": 20
}
```

## 餐厅门面图片绑定（2026-11-28）

新增前已核对：档口与菜品均有图片绑定入口，餐厅只有随 `PUT /products/admin/restaurants/{id}`
全量更新的 `imageFileKey` 字段，没有独立绑定入口；前端此前也没有餐厅图片上传控件。
新增：

| 方法与路径 | 权限及行为 |
| --- | --- |
| `PUT /products/admin/restaurants/{restaurantId}/image` | 餐厅经理、总经理；请求体 `{ "fileKey": "32位文件键" }`，只更新图片列 |

约定：

- 文件必须由当前操作者先以 `bizType=RESTAURANT_IMAGE` 调用 `POST /files/upload`，
  服务端会校验上传者与业务类型，越权或文件不存在按 403/404 处理。
- 接口只更新 `image_file_key`，不覆盖名称、位置、电话、公告与排序；清空图片仍走全量更新。
- 前端绑定失败时删除本次新上传文件；网络结果不确定时先重读实体，避免误删已生效图片。

## 阶段 7 其余项评估结论（2026-11-28）

| 编号 | 结论 | 原因 |
| --- | --- | --- |
| B6 支付记录 | 暂不实施 | 支付库无窗口归属，按档口筛选需跨服务拼装订单事实；总经理全量支付流水涉及更多资金敏感字段，需单独设计脱敏与审计口径 |
| B7 库存概览 | 暂不实施 | stock-service 当前只有内部接口，没有管理端安全配置与管理范围查询链路；引入需同步补齐服务间鉴权与范围校验，属于独立加固任务 |
| B8 评价聚合队列 | 不新增 | 现有按档口分页评价接口已支持前端筛选未回复与低分评价，新增聚合接口会与评论服务重复 |
