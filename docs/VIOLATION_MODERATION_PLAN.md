# 违规处置方案：封禁截止时间 + 处罚升级制

> 状态：已实施（2026-12-02，user-service 53 例测试全绿；迁移实际编号 V15/V16，
> 因 user_db 已用到 V14，文档撰写时的 V11/V12 占位号顺延）。
> 决策记录：移除账号级 `content_restricted` 限制资料功能（已回滚，见 PENDING_TASKS B4 备注）；
> 封禁带截止时间，快捷档含「永久」；解封不做定时扫描，登录时惰性判断；
> 处罚升级制只对「封禁头像」这一类操作计数。

---

## 1. 为什么是这套方案

账号治理需要两个互补的力度：

- **封禁**（人工）：管理员判断当前这件事该不该罚、罚多久。是每一次处置的落地动作。
- **升级制**（自动）：管理员只表达"这是违规"，系统替他记住前科、执行默认量刑。
  解决的问题是**重犯**——一次性重置挡不住"清完立刻再传"，管理员不该靠记忆盯惯犯。

被否掉的替代方案，留档防止反复提出：

| 方案 | 否掉的原因 |
|---|---|
| 账号级 `content_restricted`（限制资料） | 制造"能登录、能下单、就是改不了头像昵称"的中间态，管理员要理解三种账号状态，语义与封禁重叠。已于 2026-12-01 移除并回滚 |
| 定时扫描到期封禁 | 引入定时任务与运维负担；登录惰性判断 + 存量令牌过滤已覆盖全部场景，无窗口问题（见 §3.3） |
| 所有违规类型统一计数升级 | 刷单封禁和头像违规性质不同，混在一个前科账本会导出"因刷单被封的人解封后传张违规头像直接升格封 7 天"的荒谬结果 |

## 2. 封禁语义（改造成现有启停接口）

### 2.1 数据模型

`users` 表新增一列（迁移 `user_db V11`）：

```
banned_until DATETIME NULL
  COMMENT '封禁截止时间：仅 status=0 时有意义；NULL 表示永久封禁'
```

约定：**`status=0` 且 `banned_until IS NULL` = 永久封禁**；`status=1` 时该列必须为空
（解封时由服务端清掉历史值，防止残留的过去时间被误判）。

### 2.2 接口改造

`PUT /users/{userUuid}/status`（现有 `UserStatusAdministrationController`）请求体扩展：

```json
{ "status": 0, "bannedUntil": "2026-12-08T00:00:00" }
{ "status": 0 }                        // 永久封禁
{ "status": 1 }                        // 解封；此时 bannedUntil 必须缺省，否则 400
```

服务端校验：解封携带截止时间 → 400；封禁时给出的截止时间必须晚于服务器当前时间 → 400；
其余校验不变（最后管理员保护 409、幂等返回等）。审计 `USER_STATUS_UPDATE` 的新值带截止时间
（形如 `0:2026-12-08T00:00`），永久封禁只写状态值，审计里能直接看出有没有量刑。

### 2.3 生效机制（为什么不需要定时扫描）

- **封禁即时生效**：身份内部查询按 `status=1` 过滤（`selectIdByUuid`），被封账号的存量令牌
  在下一次请求即 401，登录被拦。与"停用"同一条通道，无需新增机制。
- **到期自动恢复**：登录与令牌刷新路径在读到 `status=0` 且 `banned_until <= NOW()` 时执行
  条件更新 `releaseExpiredBan`（带 `status=0 AND banned_until IS NOT NULL AND banned_until <= NOW()`
  条件，可安全重试、并发安全），翻回 `status=1` 并清空列。**用服务器时间判断**，不信任客户端。
- 定时扫描**明确不做**：惰性判断已覆盖"下次登录自动恢复"；封禁中的账号本来就不该有任何活动会话
  （封禁动作本身已让存量令牌下一次请求失效）。

## 3. 处罚升级制（只对「封禁头像」计数）

### 3.1 前科账本：`user_violation` 表（迁移 `user_db V12`）

```sql
CREATE TABLE user_violation (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id     BIGINT       NOT NULL COMMENT '违规用户 ID',
    type        VARCHAR(32)  NOT NULL COMMENT '违规类型，当前仅 AVATAR（违规头像）',
    detail      VARCHAR(255) NOT NULL DEFAULT '' COMMENT '处置摘要（如被封的原文件键）',
    action      VARCHAR(32)  NOT NULL COMMENT '本次执行的处罚：WARN / AUTO_BAN_7D / NONE',
    operator_id BIGINT       NOT NULL COMMENT '触发处置的管理员用户 ID',
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_user_violation_user_type_time (user_id, type, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
  COMMENT = '违规前科记录：处罚升级制的计数来源';
```

索引按 `(user_id, type, created_at)` 建，覆盖"查某人某类 30 天内的前科"这一唯一查询模式。

### 3.2 升级规则（挂在 `resetUserAvatar` 内）

管理员照常只点"封禁头像"，系统在重置成功后自动决定要不要加罚：

```
重置成功（封内容 + 删文件 + 清列 + 审计）之后：
  n = 该用户 AVATAR 类型、最近 30 天内的前科条数（含本次之前的）
  n == 0 → 处罚 = WARN       ：调通知服务发警告（"头像违规已重置，再犯将封号 7 天"）
  n >= 1 → 处罚 = AUTO_BAN_7D：直接封禁 7 天（banned_until = now + 7d），
             并以系统身份写一条 USER_STATUS_UPDATE 审计（前后值注明自动升级）
  每次都插入一条 user_violation 记录（type=AVATAR，action=实际执行的处罚）
```

三条边界：

1. **30 天窗口用服务器时间滚动计算**，没有"自然月"之类的模糊口径；窗口外的前科不参与计数。
2. **升级是自动量刑、不是终审**：管理员事后仍可手动解封或改期，系统只是替管理员执行默认值。
3. **管理员手动封禁（启停接口）不进前科**：只有"封禁头像"这一类操作写入 `user_violation`。

### 3.3 通知失败不阻断

警告通知调 notification-service，**尽力而为**：调用失败只记 WARN 日志（或 503 透传给管理员的
仅限于"重置本身失败"的场景），不回滚重置、不回滚前科记录、不阻断自动封禁。处罚是主业务，
通知是附带的告知义务。

### 3.4 事务与顺序

`resetUserAvatar` 现有四步（封内容 → 删文件 → 清列 → 审计）顺序不变；升级逻辑插在审计之后：

- 前科插入、自动封禁与重置同事务（本地可回滚，失败则整体重试——重置是幂等安全的）。
- 通知调用放事务提交后（或最外层 try-catch 吞掉），避免事务挂起期间的外部调用拖长锁持有时间。

## 4. 管理端改造（`oreder_sys_cloud_admin`）

| 位置 | 改动 |
|---|---|
| `src/api/accounts.ts` | `updateUserStatus` 增加 `bannedUntil?: string` 参数；`AdminUserSummary` 增加 `bannedUntil: string \| null`（后端目录 VO 同步） |
| 账号页「停用/启用」按钮 | 文案改「封禁/解封」；封禁确认框内置快捷档：**1 天 / 7 天 / 30 天 / 永久 / 自定义日期时间**，默认选中 7 天；解封确认框不带时间 |
| 账号列表 | status=0 的行显示"封禁中 · 至 xxxx-xx-xx"或"永久封禁"；到期时间来自目录接口 |
| 确认框文案 | 说清三件事：存量令牌立即失效、到期自动恢复（无需人工解封）、永久封禁只能人工解封 |

## 5. 实施步骤（均已落地）

后端（`user-service`，迁移走 `tools/` 既有模式：先备份再执行）：

1. 迁移 V15（`users.banned_until` + 索引）+ V16（`user_violation` 表）。已在开发库执行并核验
   （执行前 users 备份 19 行；注释 HEX 校验正常）。
2. `UserStatusUpdateRequest` 加 `bannedUntil`；`UserService(UserImpl).updateUserStatus` 改封禁语义
   （文案"停用"→"封禁"、校验截止时间、写/清 `banned_until`、审计带量刑如 `0:2026-12-09T08:00`）。
3. 登录（`authenticate`）与身份解析（`UserUuidLookup.findInternalId`，覆盖本地与 HTTP 内部两条
   路径）接惰性解封（`releaseExpiredBan` 条件更新）。
4. `resetUserAvatar` 接升级制：查 30 天前科 → WARN / AUTO_BAN_7D → 写 `user_violation`；
   通知走 `ViolationWarningClient`（Feign → notification-service 新端点
   `/internal/notifications/violation-warning`，新增 SYSTEM 治理分类，不受用户偏好控制），
   事务提交后发送，失败只记日志。安全降级：目标已封禁或最后一个启用的系统管理员时自动封禁
   降级为警告（避免覆盖更重量刑 / "无人可管理"死局）。
5. 目录 VO/SQL 加 `banned_until`（三处查询：管理员目录、范围候选、经理候选）。
6. 测试：8 个测试类 53 例全绿（封禁校验/审计量刑/最后管理员保护；首违 WARN、二违自动封、
   已封禁与最后管理员降级、通知失败不阻断；惰性解封到期恢复/未到期拒绝）。

管理端（`oreder_sys_cloud_admin`）：

7. accounts.ts `updateUserStatus(userUuid, status, bannedUntil?)` + `AdminUserSummary.bannedUntil`；
   「停用/启用」改「封禁/解封」；封禁走量刑对话框（快捷档 1 天/7 天/30 天/永久/自定义，
   默认 7 天）再二次确认；列表封禁行显示"封禁至 xx / 永久封禁"；37 例单测与类型检查通过。
8. 文档：本文档落地记录、ADMIN_ROLE_SYSTEM_ADMIN §5 失败语义表、PENDING_TASKS 登记。

## 6. 失败语义

| 场景 | HTTP | 行为 |
|---|---|---|
| 解封时携带 bannedUntil | 400 | 解封不接受封禁截止时间 |
| 封禁截止时间在过去 | 400 | 封禁截止时间必须晚于当前时间 |
| 封禁最后一个启用的系统管理员 | 409 | 沿用现有保护 |
| 重复封禁同一状态 | — | 幂等返回，不写库不审计（沿用现状） |
| 通知服务不可用（警告通知） | — | 记日志，处罚照常生效，不给管理员报错 |
| 升级制查前科失败 | — | 同事务回滚整体重置，管理员重试即可 |

## 7. 明确不做

- **定时解封扫描**：不做（理由见 §2.3）。
- **封禁/解封的站内通知**：被通知的只有被警告的违规者本人（升级制 WARN）；普通封禁不通知，
  用户登录时自然发现。
- **前科的人工增删**：`user_violation` 只由系统写入，管理端不提供编辑入口；有争议走"解封"。
- **升级制的举报/评论违规扩展**：等 B6 举报落地后按类型逐个评估是否纳入，不预留通用框架。
