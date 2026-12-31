# 部署方案（单机 · Windows 与 Linux/.deb）

> 建立日期：2026-12-30
> 范围：后端 `order_system_cloud`（18 个可运行服务）、学生端 `order_system_cloud_user`（uni-app x）、管理端 `oreder_sys_cloud_admin`（Vue）
> 目标形态：**单台机器**，Windows 侧用于演示/联调，Linux 侧以 **.deb 包** 分发
> 定位：先定部署形态、产物、流程与脚本职责，确认后再落脚本；本文不包含脚本实现

---

## 0. 结论先说

- **要写安装脚本和更新脚本**，但脚本长什么样由部署形态决定，所以本文件先定形态。
- 仓库现状是「**中间件已能一键起，18 个业务服务没有任何部署入口**」——服务目前靠 IDEA 的 `.run/*.xml` 或手动 `java -jar` 逐个启动，没有统一安装/更新/回滚。
- 推荐形态：**中间件用 Docker Compose（两平台一致）+ 业务服务打 jar（Linux 打成 .deb 由 systemd 管理，Windows 用 WinSW/NSSM 注册服务）**。理由见 §2。
- 两个必须你拍板的点见 §2.3（中间件用 Docker 还是宿主安装；是否接受为打包引入 Maven 构建）。

---

## 1. 现状盘点

### 1.1 已有

| 资产 | 位置 | 能做什么 |
|---|---|---|
| 中间件 Compose | [docker-compose.yml](file:///e:/order_system_cloud/docker-compose.yml) | MySQL/Redis/Nacos/Seata 常驻；MongoDB/ES/Milvus/MQ/Nginx/SkyWalking 用 profile 按需起 |
| 网关镜像 | [Dockerfile](file:///e:/order_system_cloud/Dockerfile) | 只构建 `gateway-service` 一个（多阶段 Maven 构建） |
| 中间件 Windows 服务脚本 | [install-services.ps1](file:///e:/order_system_cloud/scripts/windows-services/install-services.ps1) | 把 Nacos/Seata/RocketMQ/Nginx/ES/MongoDB 注册为 Windows 服务（**绑死 `E:\dev-services` 本机路径，是开发机脚本**） |
| Nacos 路由配置源 | [docs/nacos/gateway-service.yaml](file:///e:/order_system_cloud/docs/nacos/gateway-service.yaml) | 网关路由的发布源（另有 `product-service-degrade-rules` 降级规则） |
| 环境变量模板 | [.env.example](file:///e:/order_system_cloud/.env.example) | 全部服务与中间件的变量清单（数据库、Redis、JWT、令牌、SMTP、AI、向量库等） |
| 数据库迁移 | `docs/database/migrations/{库名}/V*.sql` | 按库分目录的 SQL 迁移（**无 Flyway，需手动按序执行**） |
| 辅助脚本 | `backup/*.sh`、`tools/*.py` | 备份、迁移执行、种子数据等零散工具 |
| 服务运行配置 | `.run/*.xml` | IDEA 每个服务的启动配置（端口、环境变量参考） |

### 1.2 缺失（"部署"缺的就是这些）

1. **18 个业务服务没有部署入口**：无 Dockerfile、无 jar 打包/服务注册脚本、无统一启动/停止。
2. **没有部署文档**（`docs/` 下无 DEPLOYMENT）。
3. **数据库迁移没有统一执行入口**：脚本散落，缺"已执行到哪一版"的记录机制。
4. **配置分发没有统一约定**：目前靠根 `.env` + 各服务 `application.yml` + 环境变量，未定义部署机上配置放哪。
5. **前端发布未定义**：学生端 H5 产物路径、管理端 `dist` 与管理端/学生端各自的 API 基址未纳入部署流程。

---

## 2. 部署形态建议

### 2.1 推荐形态

```
                    ┌────────────────────────── 单台机器 ──────────────────────────┐
  浏览器 ──▶ Nginx :8088 ──▶ Gateway :9090 ──▶ 16 个业务服务 (9091~9116)          │
             │ 静态资源(学生端 H5 / 管理端 dist)                                   │
             └───────────────────────────────────────────────────────────────   │
  中间件 (Linux: Docker Compose / Windows: 宿主服务):                              │
     MySQL9095 · Redis9096 · Nacos9097 · Seata9109                                 │
     · RocketMQ9876 · ES9200 · MongoDB27017 · Milvus · SW                          │
```

- **中间件**：**按平台分治（D1-b）**——Linux 用 Docker Compose（compose 已就绪，改动最小）；Windows 用宿主安装（沿用 `install-services.ps1` 思路，去掉 `E:\dev-services` 硬编码，改成本机可用路径）。两平台脚本各自维护。
- **业务服务**：统一打 **可执行 fat jar**，注册为系统服务（D5 定案）。
  - **Linux**：每个服务一个 **`.deb` 包**（jdeb 打包，D3 定案），jar 放 `/opt/order-system/<service>/`，环境变量文件放 `/etc/order-system/<service>.env`，systemd unit 由包安装；`dpkg -i` 升级、旧包可回退。
  - **Windows**：自包含压缩包 + 就地安装，18 个服务各用 **WinSW** 注册为一个 Windows 服务（详见 §10.1）。
- **前端**：
  - 学生端 uni-app x 的 **H5 产物**由 Nginx 托管（产物路径 `unpackage/dist/build/nginx-web`，见 compose 的 nginx 挂载）。
  - 管理端 Vue 的 `dist` 由 Nginx 托管（另一个 server 或另一端口）。
  - 两者都通过 Nginx 把 `/api` 反代到 Gateway，保证同源。

### 2.2 备选形态（如果你更想要"全容器化"）

为 18 个服务各写 Dockerfile（或一个通用多阶段 Dockerfile + 构建参数），compose 加一个 `app` profile 一次起全部。优点：一致、可复制、更新即换镜像。代价：改造量更大，且现有本地开发大量依赖"服务跑在宿主 JVM"（Seata TM/RM 在宿主、SkyWalking agent 在 `.local`），需要一并调整。**本轮不选，作为将来上生产/多机时的演进方向。**

### 2.3 已定案（2026-12-30）

| # | 事项 | 定案 | 影响 |
|---|---|---|---|
| D1 | 中间件运行方式 | **(b) Windows 宿主安装 + Linux Docker** | 安装脚本两平台各一套；Windows 侧复用 `install-services.ps1` 思路去硬编码 |
| D2 | 打包是否运行 Maven | **授权部署流程运行 Maven** | 构建脚本可直接 `mvn package` 打 jar；jdeb 打包也在 Maven 内完成 |
| D3 | .deb 打包方式 | **(c) `jdeb` Maven 插件** | 纯 Java、跨平台，**Windows 上也能出 `.deb`**；不依赖 dpkg-deb/fpm/Ruby |
| D4 | 配置集中方式 | (a) Linux `/etc/order-system/*.env` + systemd `EnvironmentFile`；Windows 同集中目录 `.env` | 密码集中下发，不散落各 `application.yml` |
| D5 | 业务服务形态 | **jar + 系统服务**（Linux .deb/systemd；Windows **WinSW**，见 §10.1） | 不做全容器化；保持现有宿主 JVM 开发方式 |

---

## 3. 组件与端口清单（据各服务 `application.yml` 与 README 核准）

### 3.1 业务服务（18 个）

| 服务 | 端口 | 依赖中间件 | 依赖数据库 |
|---|---|---|---|
| gateway-service | 9090 | Nacos、Redis | — |
| order-service | 9091 | Nacos、Redis、RocketMQ、Seata | order_db |
| user-service | 9092 | Nacos、Redis | user_db |
| product-service | 9093 | Nacos、Redis、RocketMQ、ES | product_db |
| auth-service | 9094 | Nacos、Redis | （认证数据） |
| payment-service | 9101 | Nacos、Redis、RocketMQ | payment_db |
| file-service | 9102 | Nacos | file_db |
| cart-service | 9103 | Nacos、Redis | —（Redis 存储） |
| stock-service | 9104 | Nacos、RocketMQ、Seata | stock_db |
| comment-service | 9105 | Nacos、RocketMQ、MongoDB | comment_db |
| search-service | 9106 | Nacos、ES | — |
| notification-service | 9107 | Nacos、Redis、RocketMQ | notification_db |
| statistics-service | 9111 | Nacos、RocketMQ | statistics_db |
| recommendation-service | 9112 | Nacos、RocketMQ | recommendation_db |
| coupon-service | 9113 | Nacos、RocketMQ | coupon_db |
| support-service | 9114 | Nacos、RocketMQ | support_db |
| audit-service | 9115 | RocketMQ | audit_db |
| ai-service | 9116 | Nacos、Milvus、RocketMQ | ai_db |

> 端口多可用环境变量覆盖（如 `CART_SERVICE_PORT`、`RECOMMENDATION_SERVER_PORT`、`SUPPORT_SERVER_PORT`、`AI_SERVER_PORT`、`AUDIT_SERVER_PORT`）。

### 3.2 中间件

| 组件 | 端口 | 用途 |
|---|---|---|
| MySQL 8 | 9095 | 各域独占库（user/product/order/payment/stock/coupon/comment/notification/statistics/recommendation/support/file/ai/audit） |
| Redis | 9096 | 黑名单、购物车、榜单缓存、票据、限流、验证码 |
| Nacos | 9097（控制台 9098） | 服务注册发现；网关路由经配置发布 |
| Seata TC | 9109（控制台 9108） | 下单/取消全局事务 |
| RocketMQ | 9876 | 事件总线（topic 随 compose 的 `rocketmq-init` 初始化） |
| Elasticsearch | 9200 | `menu-products-current` 索引 |
| MongoDB | 27017 | 评价正文 |
| Milvus | 19530 | 菜单向量（AI 检索） |
| SkyWalking | 11800/12800（UI 18080） | 链路追踪 |
| Nginx | 8088 | 静态资源 + API 反代 |

---

## 4. 构建产物

| 产物 | 构建命令 | 产出位置 |
|---|---|---|
| 后端 jar ×18 | `mvn -q -DskipTests package`（根目录，多模块） | 各服务 `target/<service>-*.jar` |
| 学生端 H5 | HBuilderX 发行 → H5（**非 npm 项目**，`.uvue`/`.uts`） | `order_system_cloud_user/unpackage/dist/build/nginx-web` |
| 管理端静态 | `npm run build`（= `vue-tsc --build` + `vite build`） | `oreder_sys_cloud_admin/dist` |

**构建前提**：JDK 25（见根 Dockerfile 的 `eclipse-temurin:25`）、Maven 3.9、Node ≥ 22.18、HBuilderX（学生端）。

> **Maven 授权已定（D2）**：用户已授权部署/打包流程运行 Maven，因此 `build` 脚本可直接执行 `mvn package`；`.deb` 由 jdeb 在同一 Maven 构建内产出（见 D3）。仍保留"他机构建产物"的可能：若部署机不便装 JDK/Maven，可只把 jar/`.deb` 送上部署机。

---

## 5. 配置与环境变量

- **服务配置来源**：各服务 `application.yml`（仓库内默认值）+ 环境变量覆盖。Nacos 在本项目**只做服务注册发现**；各服务 `spring.config.import` 只导入本地/类路径文件（如 `audit-mq.yml`、`email-local.properties`），**不从 Nacos 拉远程配置**。
- **必须发布到 Nacos 的只有网关路由**：把 [docs/nacos/gateway-service.yaml](file:///e:/order_system_cloud/docs/nacos/gateway-service.yaml) 发布为 Nacos 配置（dataId `gateway-service.yaml`，group `DEFAULT_GROUP`），网关才能转发到各服务。
- **关键变量**（生产必须替换开发默认值）：数据库各域账号密码、`REDIS_PASSWORD`、`NACOS_USERNAME`/`NACOS_PASSWORD`、`INTERNAL_SCOPE_TOKEN`（各服务取值必须一致）、`INTERNAL_ORDER_TOKEN`、`PAYMENT_CHANNEL_SECRET`、`EMAIL_VERIFICATION_SECRET`、`MAIL_USERNAME`/`MAIL_PASSWORD`、JWT 密钥路径、AI 云端密钥（只从环境变量注入，禁止入库/入仓库）。完整清单见 [.env.example](file:///e:/order_system_cloud/.env.example)。
- **集中方式（建议 D4-a）**：Linux 每个服务一个 `/etc/order-system/<service>.env`，systemd 用 `EnvironmentFile=` 注入；Windows 放同一集中目录，由安装脚本写入服务环境。避免把密码散落在每个服务的 application.yml。

---

## 6. 首次安装流程（install）

顺序（对应 README 的启动顺序建议）：

1. **前置检查**：机器内存（全量约需 4–6GB）、Docker/端口占用（9090/tcp 网关、9095 MySQL、9097 Nacos 等）。
2. **起中间件**：`docker compose up -d mysql redis nacos seata` + 需要的 profile（`mq`/`comment`/`search`/`milvus`）。
3. **建库与账号**：创建各域数据库与最小权限账号（账号按域分配，如 `order_db`/`order_user`）。
4. **执行数据库迁移**：按 §8 逐库按版本号顺序执行 `docs/database/migrations/{库}/V*.sql`。
5. **发布 Nacos 路由**：上传 `gateway-service.yaml`；首次登录 Nacos 控制台改密码并回写变量。
6. **安装业务服务**：
   - Linux：`dpkg -i order-system-<service>_<ver>.deb`（每个服务一个包），systemd 单元随包安装。
   - Windows：解压 jar 到固定目录，注册为服务。
7. **启动**：先各业务服务，最后 gateway；按端口做健康检查。
8. **发布前端静态包**：学生端 H5 与管理端 `dist` 交由 Nginx 托管，配置 `/api` 反代到 Gateway。
9. **初始化管理员**：用 `USER_ADMIN_BOOTSTRAP_*` 变量开启一次引导，或按现有流程建号。

---

## 7. 增量更新流程（update）与回滚（rollback）

### 7.1 update

1. **构建产物**：得到新的 jar / .deb / 前端静态包。
2. **数据库先行**：若有新增迁移，先按 §8 执行（**迁移必须向后兼容**：先加列/加表，删除类改动延后一个版本）。
3. **停服务**：按依赖倒序停（gateway 先停，再业务服务）。单机停机更新即可。
4. **替换产物**：
   - Linux：`dpkg -i` 新包（dpkg 自动保留旧版信息，可 `apt --reinstall` 回退到旧包）。
   - Windows：备份旧 jar，替换。
5. **起服务**：按顺序起，逐个健康检查（`/actuator/health` 或端口探测）。
6. **前端**：替换 Nginx 静态目录（旧目录留一份可切回）。
7. **失败即回滚**：任一步失败 → 见 7.2。

### 7.2 rollback

- 保留**上一版 jar/.deb 与上一版前端静态目录**（建议部署目录下 `releases/<timestamp>` + `current` 软链接切换，Linux 直接切软链接即可秒级回滚）。
- 数据库迁移**不做自动回滚**（有数据风险）；要求迁移本身可兼容旧代码，回滚只需回退代码/产物，不回退库结构。
- 回滚后同样按 7.1 第 5 步做健康检查。

---

## 8. 数据库迁移

现状：迁移为 `docs/database/migrations/{库名}/V*.sql` 的逐文件脚本（全部按库归档，迁移根目录不放散装 SQL），未引入 Flyway；统一入口由 Windows 部署脚本 `scripts/deploy` 提供（每库 `schema_migration` 记录表 + SHA-256 校验，见 §10.1）。

- 迁移记录表（每库一张 `schema_migration(version, name, applied_at, checksum)`）已实现：已执行且校验和一致则跳过；**校验和不一致直接中止**（已应用的迁移不可修改，需人工核对后同步记录，相当于 Flyway repair）。
- 统一执行脚本按来源目录顺序、目录内按版本号排序逐一执行；同一库内版本号重复会直接中止；**每个脚本首条可执行语句必须是 `SET NAMES utf8mb4;`**（项目强制约定，否则中文注释落库乱码），当前全部迁移脚本已满足。
- **存量库接入**：库内已有业务表但 `schema_migration` 记录为空时，`install`/`update`/`migrate` 会先统一中止并列出存量库，避免把未执行过的迁移当作已完成或跑到一半失败；运维确认存量结构已与当前发布包一致后，执行 `order-system.ps1 adopt`（或为上述命令附加 `-AdoptExisting`），将当前包内该库全部脚本的相对路径、版本与 SHA-256 以单条语句写入记录表作为基线，**不重复执行历史脚本**。全新空库仍按正常流程执行全部脚本；未核对结构时不要登记基线，否则未执行的脚本会被跳过。
- 建库、建服务账号与授权由部署工具按 `deploy.env` 统一执行（`ALTER USER` 强制对齐密码；audit_db 仅授 INSERT/SELECT）；迁移脚本不再硬编码账号与密码。
- 执行前对目标库做备份（`backup/` 已有备份脚本可复用）。
- 迁移脚本里避免不可逆操作；删除类改动延后一个版本。

---

## 9. 前端发布

| 端 | 构建 | API 基址配置 | 托管 |
|---|---|---|---|
| 学生端 | HBuilderX 发行 H5 | `common/config.uts` 的 `API_BASE_URL`（当前写死 `http://localhost:8088/api` 等，需按部署环境改） | Nginx 静态目录 |
| 管理端 | `npm run build` | `.env` 的 `VITE_GATEWAY_URL` / `VITE_API_BASE_URL`（默认同源 `/api`，由反代转发） | Nginx 静态目录 |

要点：两端都走 Nginx 同源 `/api` 反代到 Gateway，避免跨域；学生端基址当前在源码里写死，部署前需抽成构建期变量或改为同源相对路径。

---

## 10. 脚本设计（形态已定，待实现）

拟交付的脚本与其职责（两平台各一套：Linux `*.sh` / Windows `*.ps1`）：

| 脚本 | 职责 | 关键点 |
|---|---|---|
| `build` | 后端打发布包 + 前端构建（Linux 另由 jdeb 打 `.deb`） | **Windows 打包改用 Maven assembly**：由 `deploy-package` 模块跑 `maven-assembly-plugin` + 描述文件，`mvn -Pwindows-package package` 直接产出发布 zip，不再写独立打包脚本；已授权运行 Maven（D2）；`.deb` 由 jdeb 在 Maven 内产出（D3） |
| `install` | §6 全流程 | 幂等；已存在则跳过或升级；失败可重入 |
| `update` | §7.1 | 保留上一版；健康检查失败自动回滚 |
| `rollback` | §7.2 | Linux 重装旧 `.deb` / 切 `current` 软链接；Windows 换回旧 jar |
| `migrate` | §8 | 按记录表增量执行；先备份 |
| `adopt` | §8 存量库接入 | 仅为已有业务表且无迁移记录的库登记当前脚本基线，不执行历史脚本 |
| `status` / `health` | 各服务端口与 `/actuator/health` 巡检 | 供人工核对与 update 判断 |

> 这些脚本尚未编写。§2.3 的 D1–D5 已定案，可按此落实现。

### 10.1 Windows 侧定案（2026-12-30，TB 式交付）

参照 ThingsBoard 的 Windows 包模型，Windows 侧收敛为**单一主流形态**（不再并列 NSSM 等备选）：

- **交付物**：自包含压缩包 `order-system-windows-<版本>.zip`，由 Maven assembly 在 `deploy-package` 模块打出（`mvn -Pwindows-package package`，产物在 `deploy-package\target\`）。
- **安装形态**：**就地安装**——解压目录即部署目录，服务指向该目录，路径用相对量，整包替换即升级。
- **服务封装**：**WinSW**，每个服务一个 `<服务名>.exe` + `<服务名>.xml`，共 **18 个独立 Windows 服务**。
- **入口**：包内 `order-system.ps1 <install|update|rollback|adopt|migrate|status|start|stop|restart|uninstall>`（单入口 + 子命令）。
- **数据库初始化**：包内无内建 InstallApplication（与 TB 的差异），由 `order-system.ps1` 建库建号 + 跑 `docs/database/migrations/{库名}/` 的分库 SQL 增量迁移（`schema_migration` 记录表）；存量库用 `adopt`（或 `-AdoptExisting`）登记基线后继续增量迁移。
- **与 TB 的异同**：同——自包含包、就地安装、WinSW 服务、install/upgrade/uninstall 脚本；异——TB 单体单服务、由 jar 内 `ThingsboardInstallApplication` 建表，本项目 18 服务、用按库归档的 SQL 迁移脚本。

包内结构：

```
order-system-windows-<版本>\
├─ lib\                      config.ps1、deploy-common.ps1（共享常量与函数）
├─ order-system.ps1          安装/更新/回滚/迁移/巡检入口
├─ order-system.cmd          双击启动器（可选）
├─ services\<服务名>\         <服务名>.jar（安装后在同目录生成 <服务名>.exe/.xml）
├─ config\deploy.env.example  变量模板（首次安装据此生成 deploy.env）
├─ assets\WinSW.exe、gateway-service.yaml
└─ sql\migrations\<库名>\    全部迁移 SQL（按库名分目录）
```

出包件（2026-12-31 已就位）：

| 件 | 位置 | 说明 |
|---|---|---|
| assembly 描述文件 | `scripts/deploy/assembly/windows.xml` | 定义 zip 内各文件的来源与落点 |
| 打包模块 | `deploy-package/pom.xml` | 依赖全部 18 个服务模块，故在 reactor 中最后构建；assembly 绑其 `package` 阶段 |
| 出包开关 | 根 `pom.xml` 属性 `pkg.skip.windows` + `windows-package` profile | 默认不出包，`mvn -Pwindows-package package` 触发 |
| `assets/WinSW.exe` | `scripts/deploy/payload/assets/WinSW.exe` | WinSW v2.12.0（WinSW-x64.exe），已入库 |
| `config/deploy.env.example` | `scripts/deploy/payload/config/deploy.env.example` | 变量模板，安装时复制为 `deploy.env` |
| `assets/gateway-service.yaml` | 由 `docs/nacos/gateway-service.yaml` 组装进包 | 安装时发布到 Nacos |
| `order-system.cmd` | `scripts/deploy/payload/order-system.cmd` | 双击启动器，透传参数到 `order-system.ps1` |

构建命令（已授权运行 Maven）：

```powershell
mvn -Pwindows-package -DskipTests package
# 产物：deploy-package\target\order-system-windows-1.0.0-SNAPSHOT.zip
```

> 出包必须走**专门模块**而非根聚合 pom：根 pom 是全部子模块的父 pom，在 reactor 中最早构建，
> 那时服务 jar 还不存在；maven-assembly-plugin 对缺失的 `<file>` 只告警不报错，会静默产出缺少 jar 的空壳包。

---

## 11. 启动顺序与健康检查

- **顺序**：中间件（MySQL → Nacos → Redis → Seata → RocketMQ → ES → MongoDB → Milvus）→ 发布 Nacos 路由 → 各业务服务 → **Gateway**。
- **健康检查**：服务暴露 `management.endpoints.web.exposure.include=health,info,metrics`，用 `/actuator/health` 判断；中间件用 compose 的 healthcheck 或端口探测。
- **注意**：
  - 一次性容器 `rocketmq-init` 只在创建时执行；新增 topic 后需 `docker compose --profile mq up -d --force-recreate rocketmq-init`，否则生产者报 `No route info of this topic`。
  - Gateway 容器与 IDEA 直启进程不能同时占 9090。
  - `docker compose down -v` 会删数据卷，操作前确认。

---

## 12. 验收清单（部署完成后逐项核对）

- [ ] 中间件全部 `healthy`，Nacos 控制台可见 18 个服务注册。
- [ ] 各服务 `/actuator/health` 为 `UP`。
- [ ] 经 Nginx → Gateway 能完成一次登录、一次下单、一次支付（回归关键链路）。
- [ ] 前端两端页面可打开，接口同源可达，无跨域报错。
- [ ] 数据库迁移记录表与已执行脚本一致。
- [ ] `down -v` 之外的重启（`restart` / 服务重启）后系统仍可用。
- [ ] 备份脚本可对关键库完成一次备份并校验。

---

## 13. 风险与待决事项

| 风险/待决 | 说明 | 处置 |
|---|---|---|
| 打包需 Maven | 项目约定默认禁止擅自运行 Maven | **已授权（D2）**：部署/打包流程可运行 Maven |
| 迁移无版本记录 | 无法判断"执行到哪一版"，重复执行有风险 | 上线前补迁移记录表（§8） |
| 已有依赖未真实构建验证 | PENDING_TASKS 的 A1：7 个 pom 改动未过真实构建/启动 | 首次部署必须完整构建并逐服务启动核对 |
| 配置散落 | 密码写在多份 application.yml 默认值里 | 部署时用集中 env 覆盖（D4） |
| 单机内存 | 全量启动 4–6GB | 按链路按需启动，或升配 |
| 学生端基址写死 | `common/config.uts` 硬编码 | 部署前抽成构建期变量/改同源 |
| 全容器化诉求 | 若将来要上生产/多机 | 按 §2.2 演进为全容器化 |
| ~~auth-service JWT 密钥路径写死~~ | `application.yml` 原为固定 Linux 路径，未走环境变量 | **已修复（2026-12-31）**：改为 `${JWT_ISSUER:...}` / `${JWT_PRIVATE_KEY_LOCATION:...}` / `${JWT_PUBLIC_KEY_LOCATION:...}`，与其余服务一致，部署时按部署机路径覆盖 |

---

## 附：决策记录与下一步

决策已于 2026-12-30 定案（见 §2.3）：D1=b（Windows 宿主 + Linux Docker）、D2=授权运行 Maven、D3=jdeb、D5=jar + 系统服务。**Windows 侧的交付形态与出包缺件清单见 §10.1。**

下一步（Windows 包内件已补齐，尚未实际出包/安装验证）：

- **已就位**：包内脚本（`scripts\deploy\payload\`）+ assembly 描述（`scripts\deploy\assembly\windows.xml`）+ 打包模块 `deploy-package`（§10.1）。
- **待验证**：`mvn -Pwindows-package -DskipTests package` 实际出包，及解压后 `order-system.ps1 install` 的端到端安装（均需运行 Maven，**尚未执行**）。
- **已处理**：auth-service 的 JWT 密钥路径已改环境变量占位（见 §13）。
- **之后**：Linux 侧（jdeb 打 `.deb` + systemd + `*.sh`，与 Windows 同级镜像结构）；前端发布（§9）与数据库迁移入口（§8）为两端共用。
