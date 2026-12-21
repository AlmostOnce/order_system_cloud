# ADR-0001：使用 Milvus 作为独立向量库

- **状态**：已采纳
- **日期**：2026-12-17
- **决策者**：项目负责人（用户）
- **关联文档**：[AI 场景能力清单](../../features/ai/AI_SCENARIO_CATALOG.md)、[Spring AI 接入设计](../../features/ai/SPRING_AI_INTEGRATION.md)、[ai-service README](../../../ai-service/README.md)

## 1. 背景

AI 场景中，语义搜索（S1-B）、相似工单检索（S6）与帮助中心 RAG（S13）需要向量存储；跨会话长期用户偏好若做语义检索也需要按用户隔离的向量存储。2026-12-17 讨论时曾比较过：

- 复用现有 Elasticsearch 9.5.7 的 `dense_vector` + kNN / RRF；
- PostgreSQL + pgvector；
- 引入专用向量库（Milvus、Qdrant、Weaviate、Chroma 等）；
- 托管向量库（Pinecone、云厂商向量服务等）。

用户明确倾向**单独引入专用向量库**，并在 Qdrant 与 Milvus 之间最终选定 **Milvus**。本 ADR 记录决定、实现方式与约束。

## 2. 决策

1. **采用 Milvus 作为独立向量库**；现有 MySQL 继续作为业务事实源，Elasticsearch 只保留关键词检索与原有菜品索引，不再为它增加 `dense_vector` 字段。
2. **模型接入**：`ai-service` 引入 Spring AI 2.1.0 的 `spring-ai-starter-vector-store-milvus`。该 starter 传递引入 `milvus-sdk-java 2.6.21`（已从 Spring AI 2.1.0 的 BOM 与 Milvus store POM 核对），因此服务端选用 **Milvus 2.6 稳定线**，固定补丁版本 **v2.6.28**，不使用 `latest` 或 `master` 标签。
3. **本地开发部署方式**：使用 Milvus 2.6.26+ 官方 standalone 单容器模式——**内嵌 etcd + 本地存储（Woodpecker WAL）**，对应官方 `scripts/standalone_embed.sh` 的环境变量与配置方式。选择它是因为当前 WSL 内存上限仅 5GB，三容器（Milvus + etcd + MinIO）更吃资源。
4. **端口**：Milvus gRPC `19530`；健康检查/指标容器内 `9091` 映射到宿主机 `19091`，因为宿主机 `9091` 已被 `order-service` 占用。内嵌 etcd 的 `2379` 只在容器内使用，不映射到宿主机。
5. **初始集合配置**：数据库 `default`，集合 `ai_menu_vectors_v1`，维度 `1024`（对应当初固定的 `batiai/qwen3-embedding:0.6b`；2026-12-18 换官方 `qwen3-embedding:0.6b` 后集合默认名切到 `ai_menu_vectors_v2`，见 §7.3），`HNSW` 索引，`COSINE` 度量，`M=16`、`efConstruction=200`。Spring AI 2.1.0 的配置项以 `MilvusVectorStoreProperties` 的实际前缀 `spring.ai.vectorstore.milvus.*` 为准；向量库自动配置由 `spring.ai.vectorstore.type=milvus` 选择，暂不启动 Milvus 时可通过 `AI_VECTORSTORE_TYPE=none` 跳过。
6. **当前范围**：本 ADR 原定只决定选型并接入依赖、连接与集合初始化配置；2026-12-17 后续在同一决策下补齐了菜单菜品 embedding 入库与语义检索链路（见 §7），**仍不包含**混合检索融合、RAG、用户记忆与所有业务前端场景实现。

## 3. 选择理由

- **专用向量库、与 ES 分工清晰**：关键词搜索继续由 `search-service` 的 ES 承担；语义召回由 `ai-service` 通过 Milvus 承担。避免 ES 同时承担两类检索、也避免对同一批菜品维护两套向量。
- **学习价值**：Milvus 是专职向量库中 GitHub 社区规模最大的项目（2026-12 约 46.9k stars），索引、集合、分区、过滤与后续扩展的学习纵深比直接复用 ES 更深；符合项目“技术学习价值优先”的定位。
- **Spring AI 官方接入**：Spring AI 2.1.0 提供 Milvus starter（BOM 内 `spring-ai-starter-vector-store-milvus`），业务层后续可以只依赖 `VectorStore` 抽象。
- **开发资源适配**：官方 standalone 单容器模式内嵌 etcd 并使用本地存储，避免当前 5GB WSL 再运行 etcd、MinIO 两个额外容器；把 Milvus 作为独立中间件引入的运维成本压到最低。

## 4. 未选方案

| 方案 | 未选原因 |
|---|---|
| Elasticsearch `dense_vector` | 不用新增中间件，但用户明确希望独立向量库；与 `search-service` 共用 ES 会把关键词索引与向量索引的升级、内存和重建耦合在一起。 |
| PostgreSQL + pgvector | 会引入第二套关系数据库；混合检索仍需跨库/跨系统合并，与现有 MySQL 事实源形成两套关系库。 |
| Qdrant | 轻量、增长快，是上一轮推荐；用户在了解两者后选择了社区更主流、学习纵深更高的 Milvus。 |
| Pinecone 等托管服务 | 需要外网与费用，学生数据出境/合规待评估；本地自托管学习项目不适用。 |
| Weaviate / Chroma 等 | Chroma 更偏原型与 Python 生态；Weaviate 比 Qdrant/Milvus 更重，未进入最终二选一。 |
| 不引入向量库 / 只用关键词 | 无法覆盖 S1-B、S6 相似工单、S13 RAG 等需要语义召回的候选场景。 |

## 5. 影响与代价

**正面**

- 获得独立的向量检索中间件；后续语义召回、RAG 与相似检索有统一承载。
- 与关键词检索解耦，可分别扩容/调参；Milvus 集合可整体重建后切换新集合名，不影响 ES 索引。
- 预置 HNSW、COSINE 与 1024 维配置，业务代码后续只需面向 `VectorStore` / 自有仓储抽象。

**代价与风险**

- 多一个中间件需要监控、备份、升级；本地开发只覆盖单容器模式，**单容器模式不能当生产高可用方案**，且官方建议单机 standalone 备份使用三容器 Compose 模式。
- 资源：官方文档对 standalone 的要求是至少 8GB 内存、建议 16GB，4 核 CPU；当前 WSL 只有 5GB 内存，启动前需要停掉暂不用的容器释放内存（用户已知情并要求启动）。这只保证本地联调，不代表生产容量评估。
- 混合检索不再是一条 ES 查询内完成；BM25 与向量召回需要在服务层合并，或以后使用 Milvus 的稀疏+稠密混合能力（需另做验证与评测）。
- 向量是派生数据，需要同步/重建链路；当前没有商品内容变更触发 embedding 重算的实现。
- embedding 由本机 Ollama 的 `qwen3-embedding:0.6b`（1024 维）提供；更换模型或维度前必须保持模型、维度与集合 schema 一致，并按新集合重建。

## 6. 必须遵守的边界

- **事实源**：MySQL / 各业务域数据库仍是事实源。向量只用于相似度召回，不能作为价格、库存、优惠资格、订单状态的依据。
- **唯一向量写入方**：后续 embedding 入库与索引重建由 `ai-service` 统一负责（或通过其明确契约）；其它服务不得各自写同一集合。
- **集合隔离**：菜品公共索引、帮助文档、工单摘要、用户长期记忆分集合维护；用户记忆查必须带 `user_id` 过滤，不能与公共菜品数据混在同一集合里。
- **元数据**：每个向量点至少能关联来源 ID、内容 hash、embedding 模型名、维度与版本，支持全量重建；换 embedding 模型必须走新集合 + 全量重算 + 切换，禁止直接改现有集合维度。
- **写操作边界**：RAG / 向量检索只产出建议或草稿；仍有既有 AI 硬边界（不写业务数据、人工闸门、故障降级）。
- **暴露面**：当前 Milvus 未开启鉴权，端口按本地中间件惯例发布；只用于本机开发，非本机/共享网络必须加防火墙、鉴权或绑定回环地址。

## 7. 实施状态（2026-12-17）

- `docker-compose.yml` 新增 `profiles: [ milvus ]` 的 `milvus` 服务（镜像 `milvusdb/milvus:v2.6.28`，单容器 embedded etcd + 本地存储，持久化卷 `order-system-cloud-milvus-data`）。
- 新增 `docker/milvus/embedEtcd.yaml`、`docker/milvus/user.yaml`；配置文件来源与官方 v2.6.28 `standalone_embed.sh` 一致。
- `ai-service/pom.xml` 增加 Milvus starter；`application.yml` 增加 `spring.ai.vectorstore.milvus.*` 连接、集合与索引配置；`.env.example` 增加 Milvus 相关变量。
- 初始阶段 `ai-service` 只有单轮对话骨架；2026-12-17 后续已补齐**菜单菜品向量同步与语义检索**：
  - 新增 `ai_db` 迁移 `V2__create_ai_vector_document_table.sql`（登记表 `ai_vector_document`），开发库已执行并校验中文注释编码；
  - embedding 固定本地 Ollama `qwen3-embedding:0.6b`（1024 维），向量读写统一经 Spring AI `VectorStore`（Milvus）；
  - `POST /ai/vectors/menu/sync`（`SYSTEM_ADMIN` / `GENERAL_MANAGER`，写操作审计，Redis 租约防并发）从 `product-service` 内部商品快照接口拉取数据，差量/强制重建，按内容 hash 判断变化，先删后插保证失败可重试，并清理下线文档；
  - `POST /ai/vectors/menu/search` 提供 COSINE 语义召回，支持 `windowId` / `restaurantId` / `categoryId` 过滤与相似度阈值；只读、不写审计；结果仅作候选，不作为价格/库存/上下架事实；
  - 启动后差量同步一次（失败重试到成功一次）+ 每日 `04:10` 增量对账，均受 `scheduler:lock:ai-vector-menu-sync` 租约约束；
  - 新增错误码 `AI_503_05`（向量服务不可用）与 `AI_503_06`（菜单向量同步失败），`AI_VECTORSTORE_TYPE=none` 时相关接口降级而不影响对话。
  - 仍**没有** BM25+向量混合检索融合、RAG、相似工单检索、用户隔离记忆或事件驱动的实时重算。

### 7.1 启动验证记录（2026-12-17）

- `docker compose --profile milvus config --services` 可解析出 `milvus`；`docker compose --profile milvus up -d milvus` 成功拉取 `milvusdb/milvus:v2.6.28` 并启动单容器（首次拉取遇到 WSL Docker DNS 临时超时，重试成功）。
- 在保持 WSL 会话存活的情况下，容器约 30 秒后 `running/healthy`（`docker inspect` 验证），空集合状态下 `docker stats` 约 93–135 MiB 内存占用。该数值只是空闲观测，不代表加载数据/索引后的容量。
- **本机环境限制**：当前 WSL 内存上限 5GB，且实测在 `wsl.exe` 命令结束后约 20 秒 WSL 会被回收（配置里的 `vmIdleTimeout=86400000` 未能在本环境阻止回收；日志表现为 Milvus 收到 terminated 信号后退出，随后容器随 WSL 重启而重启）。这与 Milvus 配置无关。为释放内存，曾停止 SkyWalking（OAP/BanyanDB/UI）、Seata、Elasticsearch 容器；需要时可分别用 `docker compose --profile skywalking up -d`、`docker compose up -d seata`、`docker compose --profile search up -d elasticsearch` 启回。
- 当前采用一个持续存活的 WSL 会话（例如 `wsl.exe -e sleep infinity`）保活；在其存活期间 Milvus 保持 `running/healthy`。这只是本机开发环境权宜方案，**未验证脱离保活会话的持久运行**；普通开发机若 WSL 空闲回收配置生效则不需要此步骤。
- 未执行：`ai-service` 启动/Maven 构建、Spring AI 连接 Milvus 后自动创建 `ai_menu_vectors_v1` 集合（应用侧自动建集合尚未实测）。embedding 模型与向量读写另见 §7.2 的独立验证记录；该记录不等同于 `ai-service` 完整启动验收。

### 7.2 向量入库与检索验证记录（2026-12-17，社区转包 `batiai/qwen3-embedding:0.6b`）

- `batiai/qwen3-embedding:0.6b` 为本机 Ollama 已下载模型；`/api/embed` 实测输出 1024 维。
- 使用离线编译的 `ai-service` 主类直接组装真实 `OllamaEmbeddingModel` + `MilvusVectorStore`（集合 `ai_menu_vectors_verify`，1024 维、HNSW、COSINE，`initializeSchema=true` 自动建集合）与 `AiVectorMenuServiceImpl`（商品客户端/登记表/Redis 租约用内存替身），完成 20 项运行检查全部通过：初始同步、幂等重跑、增量（hash 变化）、强制重建、下线清理顺序、失败后自动重试、语义检索与 COSINE 分数、三类 metadata 过滤（Long 值）、metadata 回读、空白输入拒绝与 `VectorStore` 缺失降级。验证结束后已删除临时集合。
- **未替代**：`ai-service` Spring 容器启动、Nacos/真实 Feign、JWT 与 `@PreAuthorize` 403、真实 MySQL 登记表与 Redis 租约联调、管理审计写入与定时任务触发；这些因项目约定不运行 Maven/重启服务而未执行。完整清单见 `ai-service/README.md` §6。

### 7.3 embedding 模型切换与本机环境修复记录（2026-12-18）

**模型切换**

- 由社区转包 `batiai/qwen3-embedding:0.6b` 切换为 Ollama 官方 `qwen3-embedding:0.6b`（官方包 639MB，转包 494MB）。
- 两者维度同为 1024，但量化精度不同、向量空间互不兼容：同一批中文样本下，官方包「鸡腿饭↔宫保鸡丁」余弦 0.5908、「鸡腿饭↔牛肉面」0.5398；转包对应为 0.6036 / 0.5762，余弦值不同即证明两套向量不能混用。
- 因此按本文 §2「换 embedding 模型必须走新集合 → 全量重算 → 切换」的约定，集合默认名由 `ai_menu_vectors_v1` 切到 `ai_menu_vectors_v2`（schema 不变：1024 维、HNSW、COSINE、M=16、efConstruction=200）；旧集合 v1 在 v2 重算并校验通过后删除。
- **全量重算（2026-12-21 已执行）**：`ai-service` 以新配置启动后触发启动同步，日志记录 `collection=ai_menu_vectors_v2, model=qwen3-embedding:0.6b, dim=1024, total=75, indexed=75, skipped=0, removed=0`；集合 schema 复核为 `FloatVector dim=1024` + `HNSW/COSINE` 索引，实体 metadata 的 `embeddingModel=qwen3-embedding:0.6b`、`embeddingDimension=1024` 与配置一致。
- **检索效果实测**（查询向量由同一 Ollama 模型生成，COSINE）：「宫保鸡丁」→ 宫保鸡丁 0.6543 命中首位；「麻辣牛肉面」→ 重庆小面 0.5971 / 红烧牛肉面 0.5920 同属手工面馆；「有鸡腿的饭」→ 照烧鸡腿蔬菜饭 0.6129 命中首位。语义相关性符合预期，未见新旧模型向量混用。
- **旧集合处置**：`ai_menu_vectors_v1` 已删除，Milvus 中只保留 `ai_menu_vectors_v2`；登记表 `ai_vector_document` 只剩 v2 的 75 条，无 v1 残留登记。

**本机环境问题（与选型无关，一并记录）**

- Ollama 0.40.23 自动升级时因磁盘空间不足回滚（`upgrade.log`：拷贝 ROCm 库文件时报「磁盘空间不足」→ Abort → Rolling back），把已拷贝文件全部回滚删除，`lib/ollama/llama-server.exe` 等执行器缺失，导致模型「能列出但跑不起来」。处置：重新下载官方 `OllamaSetup.exe`（2013MB）静默重装，补齐 CPU 执行器。
- `C:\Users\DELL\.ollama` 是指向 `F:\UserData\.ollama` 的 junction（NT 原生形式 `[\??\F:\UserData\.ollama]`）。Ollama 0.40.23 读取清单走 `filepath.EvalSymlinks`，解析不了这种形式的联接，五个模型清单全部被判为 corrupt（服务端日志：`corrupt manifests detected ... Re-pull or delete to clear`），表现为 `ollama list` 为空、`ollama show` 报 model not found、`ollama create` 报 invalid model name。处置：把应用内模型目录设置与 `OLLAMA_MODELS` 环境变量都改为直连真实路径 `F:\UserData\.ollama\models`，清单读取恢复正常。
- 上述两点与向量方案本身无关，但会让「模型在本地却调不通」，排查时容易误判为模型缺失。

## 8. 后续事项

1. ~~确认本地 embedding 模型输出维度为 1024~~：已确认本机 `batiai/qwen3-embedding:0.6b` 输出 1024 维，验证结果记入 `ai-service/README.md` §6。
2. ~~设计并实现菜单商品 embedding → Milvus 同步与幂等链路~~：已实现启动/定时对账 + 手动差量/强制同步；**事件驱动（商品 Outbox 触发实时重算）仍待接入**，`search-service` 仍负责关键词检索。
3. 设计 BM25 + 向量召回的融合方式（服务层 RRF 或 Milvus 稀疏+稠密混合），以及 topK、过滤、评测集；当前只有纯向量检索。
4. S13 帮助中心 RAG 需要知识文档库、切分与引用规范；S6 相似工单检索需要历史工单摘要索引；均另行排期。
5. 生产部署改用官方三容器 Compose，关闭自动建集合（`initialize-schema=false`，由初始化流程统一建），开启鉴权并限制网络暴露面；补齐备份/恢复演练。

## 9. 参考

- Milvus 官方 Docker 独立部署说明：<https://milvus.io/docs/zh/install_standalone-docker.md>
- Milvus v2.6.28 standalone compose：<https://github.com/milvus-io/milvus/blob/v2.6.28/deployments/docker/standalone/docker-compose.yml>
- Milvus v2.6.28 standalone_embed.sh：<https://github.com/milvus-io/milvus/blob/v2.6.28/scripts/standalone_embed.sh>
- Spring AI 2.1.0 BOM 与 Milvus starter（本地 Maven 缓存核对：`spring-ai-starter-vector-store-milvus:2.1.0` → `milvus-sdk-java:2.6.21`）
- DB-Engines Vector DBMS ranking（2026-12）：<https://db-engines.com/en/ranking/vector+dbms>
