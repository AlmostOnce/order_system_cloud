# 文件服务通用化执行计划

> 目标：把现在这套「图片服务」扩成「按类型组授权的文件服务」，保留独立服务与本地存储，不新建服务、不换介质。
> 状态：方案文档，代码未动。
> 落点：`file-service`、`common-web`、`file-service/src/main/resources/application.yml`。

---

## 0. 结论先说

服务的独立性是对的，不需要合并，也不需要重写。要动的是**能力范围**：现在只接受 jpg/jpeg/png/gif/webp，上限 5MB，下载一律 `inline`。

四件事，对应四个阶段：

| # | 要补的能力 | 一句话做法 | 可独立上线 |
|---|---|---|---|
| 1 | 类型白名单 | 从「一套全局白名单」改为「按 `bizType` 查类型组，组内再比白名单」 | 是（行为等价） |
| 2 | 大小上限 | 从常量改为按组配置，同时抬高容器 `multipart` 上限 | 是 |
| 3 | 下载响应头 | `inline` / `attachment` 由类型组决定，不再一律 `inline` | 是，但必须与放开类型同一提交 |
| 4 | 调用方校验 | `common-web` 的图片门改为「调用方声明接受的组」 | 是 |

**不做**：新建服务、换 MinIO、加病毒扫描、放开 SVG/HTML/Office。

---

## 1. 现状盘点

### 1.1 已经做对的（不要动）

| 能力 | 位置 | 为什么值得保留 |
|---|---|---|
| 魔数校验，不信任扩展名与 Content-Type | `FileTypeValidator.resolveExtension` | 防止 `.exe` 改名成 `.jpg` 混进来。这是通用文件服务的地基 |
| 内容寻址存储 | `FileStorageServiceImpl.buildObjectKey` | `{sha256前2位}/{sha256}.{ext}`，同内容跨天不重复存盘，天然秒传 |
| 引用计数回收 | `FileStorageServiceImpl.delete` | 多条元数据指向同一对象键时，只有最后一条删除才回收物理文件 |
| 存储介质抽象 | `FileStorage` 接口 + `LocalFileStorage` | 换 MinIO 只需加实现，业务层不动 |
| 归属校验不放客户端手里 | `ManagedImageClient.requireImageKey` | 校验 uploaderId、bizType、bizRef 三元组，服务端说了算 |
| 路径穿越防护 | `LocalFileStorage.resolveSafely` | `normalize()` 后校验是否仍在根目录内 |

### 1.2 缺的四项

| 项 | 现状 | 位置 |
|---|---|---|
| 类型白名单 | 硬编码四种图片魔数，注释写明「白名单仅包含常见图片格式」 | `FileTypeValidator.java:10`、`:21-52` |
| 大小上限 | 常量 `MAX_FILE_SIZE = 5MB`，且容器 `max-file-size: 5MB` 双重限制 | `FileStorageServiceImpl.java:47`、`application.yml` |
| 下载响应头 | 一律 `inline`，只对图片安全 | `FileController.java:116-120` |
| 调用方校验 | `ManagedImageClient` 里再硬编码一遍图片 MIME 集合，是第二道图片门 | `ManagedImageClient.java:68-71` |

**第二道门是最容易漏的**：只在 `file-service` 放开 PDF，所有调用方仍会因为 `contentType` 不在图片集合里而拒绝，看起来像「放开没生效」。

### 1.3 三处不一致（顺手修）

| 位置 | 问题 |
|---|---|
| `FileObjectDO.java:38`、`V1__create_file_objects_table.sql:37` | 注释写 `AVATAR`，代码实际用 `USER_AVATAR`（见 `UserAvatarController.java:32`） |
| `application.yml` 的 `multipart.max-file-size: 5MB` 与 `FileStorageServiceImpl` 的常量 | 两处各自限制 5MB，改一处等于没改 |
| `ManagedImageClient` / `requireImageKey` / 变量名 `images` | 全是图片语义，扩成通用文件后会误导后来者 |

### 1.4 实际在用的 bizType（写策略表要用）

```
USER_AVATAR / WINDOW_IMAGE / PRODUCT_IMAGE / RESTAURANT_IMAGE / COMMENT_IMAGE / OTHER
```

DDL 里已有索引 `idx_biz(biz_type, biz_ref)` 和 `idx_uploader(uploader_id, biz_type)`，扩类型不需要改表结构。

---

## 2. 目标形态

### 2.1 两层判定：先识别，再授权

这是整个方案的核心，必须拆开：

```
字节内容 --[魔数识别]--> 真实格式（jpg/png/pdf/...）
                              |
                              v
         [类型组授权]  这个 bizType 允许哪些格式、多大、怎么下载
```

**识别是全局的，授权是按组的。** 如果把 PDF 魔数直接塞进现在的白名单，等于对所有 `bizType` 放开了 PDF。反过来，如果只识别图片，PDF 永远进不来。

### 2.2 类型组

| 组 | 允许格式 | 上限 | 下载方式 | 使用者 |
|---|---|---|---|---|
| `IMAGE` | jpg、jpeg、png、gif、webp | 5MB | `inline` | 头像、商品图、门店图、评价图 |
| `DOCUMENT` | pdf | 20MB | `attachment` | 工单附件（将来的第一个真实需求） |

**第一版 `DOCUMENT` 只放 PDF，不放 docx/xlsx。** 原因：docx/xlsx 本质是 zip，魔数都是 `50 4B 03 04`，与普通 zip 无法区分，要区分必须解压读 `[Content_Types].xml`，成本和攻击面都上一个台阶。没有真实需求前不碰。

### 2.3 一次上传的判定顺序

```
1. 文件非空
2. 按 bizType 查策略组 → 查不到就拒绝（当前是静默归 OTHER，必须改）
3. 字节数 ≤ 该组上限
4. 魔数识别真实格式 → 识别失败直接拒
5. 格式是否在该组允许列表内 → 不在则拒
6. 算 SHA-256、写盘（秒传判断）、落元数据
```

第 2 步是关键修正：`resolveBizType` 现在对未知值照单全收，等于「随便传个字符串就能换一组规则」。

---

## 3. 设计决策

### D1：按 `bizType` 分组，而不是全局放开

替代方案是「全局允许图片 + PDF」，实现更简单。不选的理由：类型风险与业务用途绑定。评价图是普通学生传的，工单附件是报障凭证，两者的可接受格式本来就不同。全局放开等于用最宽的那条规则约束所有场景。

### D2：`bizType` 是客户端的自我声明，**不能当权限**

这是必须先讲清的一点，否则会做出错误的授权模型。

`bizType` 由上传表单传入，任何登录用户都能填 `TICKET_ATTACHMENT`。所以：

- **分组只决定「能传什么格式、多大」，不决定「谁能传」。**
- 真正的权限边界在**引用时**：`requireFileKey` 校验 `uploaderId + bizType + bizRef` 三元组，东西传上来了也用不到别人的业务单据上。
- 若要限制「谁能传文档组」，在 `file-service` 里按 JWT `roles` 做一张 `bizType → 允许角色` 的矩阵，而不是指望客户端自觉。

第一版建议：`IMAGE` 组对全部登录用户开放；`DOCUMENT` 组配置 `upload-roles`，先只有 `STUDENT`、`STALL_MANAGER`、`RESTAURANT_MANAGER`、`GENERAL_MANAGER`、`SYSTEM_ADMIN`（工单双方都要能传）。这条不做，文档组就是个不设防的大文件入口。

### D3：下载方式由类型组决定，不是由扩展名猜

`Content-Disposition` 现在写死 `inline`。放开 PDF 后必须分流：

- `IMAGE` → `inline`，`<img>` 能直接引用
- `DOCUMENT` → `attachment; filename="..."`，强制下载

理由是 PDF 可以内嵌 JavaScript 和外部链接，浏览器内联打开等于把执行环境交给了上传者。同时保留 `X-Content-Type-Options: nosniff`。

**这一条必须和「放开类型」在同一个提交里改。** 分两次做，中间那一版就是可利用的窗口。

### D4：调用方显式声明「我接受哪个组」

`ManagedImageClient.requireImageKey` 硬编码图片 MIME 集合。改造方式：新增 `ManagedFileClient.requireFileKey(fileKey, operatorId, bizType, bizRef, allowedGroups)`，把「我接受什么」变成调用方的显式参数。

```java
// 头像：只要图片
files.requireFileKey(key, userId, "USER_AVATAR", null, FileGroup.IMAGE);
// 工单附件：只要文档
files.requireFileKey(key, userId, "TICKET_ATTACHMENT", ticketId, FileGroup.DOCUMENT);
```

`ManagedImageClient` 保留为薄包装（内部调用 `requireFileKey(..., IMAGE)`），避免一次改 5 个调用点。重命名放最后，纯机械替换，不夹在功能改动里。

### D5：容器上限按最大组设

`spring.servlet.multipart.max-file-size` 是容器层硬限制，Service 层校验在它之后。分级后必须把容器上限抬到最大组（`DOCUMENT` 20MB → 容器 25MB），否则 20MB 的 PDF 在进入 Service 之前就被容器拒掉，报的还是连接级错误，很难查。

### D6：现在不换 MinIO

`FileStorage` 抽象已经就位，但多实例部署前换掉没有收益，反而让本期无法验证。触发条件写在这里：**当 `file-service` 需要多副本部署，或单盘容量不够时**，加 `MinioFileStorage` 实现，`storage_type` 字段已经预留。

---

## 4. 分阶段执行

每个阶段都能单独停、单独上线、单独回滚。

### 阶段 0：修不一致 + 补测试（半天）

| 改动 | 文件 |
|---|---|
| `AVATAR` → `USER_AVATAR` | `FileObjectDO.java:38`、`V1__create_file_objects_table.sql:37`（仅改注释，不动 DDL 结构） |
| 为「伪装文件被拒」「路径穿越被拒」补测试用例 | `FileTypeValidatorTest`、`LocalFileStorageTest`（已有基础，补边界） |

**验收**：`mvn -pl file-service test` 全绿（注意：本仓库约定不主动跑 Maven，由你执行）。

### 阶段 1：策略外置，行为完全等价（1 天）

新增配置类，把「5MB + 四种图片」搬进 `application.yml`，**默认值与现状一致**。这一阶段不放开任何类型，跑通后线上行为应当看不出变化。

改动：
- 新增 `FilePolicyProperties`、`FileGroupPolicy`
- `FileTypeValidator` 拆成「识别」与「是否允许」两步
- `FileStorageServiceImpl.requireUploadable` 改为按策略校验

**验收**：现有 4 种图片上传、秒传、删除、引用回收的测试全部通过；上传一个 6MB 图片仍被拒，提示文案不变。

### 阶段 2：落 DOCUMENT 组 + 响应头 + 容器上限（1–2 天）

| 改动 | 位置 |
|---|---|
| 魔数表加 PDF（`25 50 44 46 2D`） | `FileTypeValidator` |
| 配置加 `DOCUMENT` 组与 `TICKET_ATTACHMENT` 映射 | `application.yml` |
| 下载头按组分流 | `FileController.loadContent` |
| `multipart.max-file-size` → 25MB、`max-request-size` → 26MB | `file-service/application.yml` |
| 未知 `bizType` 改为拒绝 | `FileStorageServiceImpl.resolveBizType` |

**验收**：
- 20MB PDF 经 `bizType=TICKET_ATTACHMENT` 上传成功，响应头 `attachment`
- 同一 PDF 用 `bizType=USER_AVATAR` 上传被拒，提示「该业务类型仅支持图片」
- 图片仍为 `inline`，`<img>` 正常显示
- 6MB 图片仍被拒，20MB 图片被拒，提示带上该组上限
- 25MB 以上文件被容器拒，错误可读

### 阶段 3：调用方接入（按第一个真实需求）

只有真的出现「工单附件」这类需求时才做，否则就是给没人走的门配钥匙。

| 改动 | 位置 |
|---|---|
| 新增 `ManagedFileClient.requireFileKey(..., allowedGroups)` | `common-web` |
| `ManagedImageClient` 改为薄包装 | 同上 |
| 内部接口返回 `fileGroup`，供调用方比对 | `FileBindingInternalController` + `BindingMeta` |
| 第一个业务接入（如工单提交时校验附件） | `support-service` |

**验收**：用文档组的 key 去填头像被拒；用别人的附件 key 被拒；图片引用行为不变。

### 阶段 4：存储抽象（暂不排期）

触发条件见 D6。需要的改动只有：新增 `MinioFileStorage implements FileStorage`、`storage_type` 写真实值、配置加 `file.storage.type`。业务层与接口层不动。

---

## 5. 代码骨架

### 5.1 配置

```yaml
file:
  storage:
    root: ${FILE_STORAGE_ROOT:file:/home/user/data/order-system/files}
  public-base-url: ${FILE_PUBLIC_BASE_URL:http://localhost:9090/api}
  # 类型组：决定格式、大小、下载方式，不决定谁能传
  groups:
    IMAGE:
      extensions: [jpg, jpeg, png, gif, webp]
      max-size: 5MB
      inline: true
    DOCUMENT:
      extensions: [pdf]
      max-size: 20MB
      inline: false
  # bizType → 组。查不到一律拒绝，不再静默归 OTHER
  biz-types:
    USER_AVATAR: IMAGE
    WINDOW_IMAGE: IMAGE
    PRODUCT_IMAGE: IMAGE
    RESTAURANT_IMAGE: IMAGE
    COMMENT_IMAGE: IMAGE
    OTHER: IMAGE
    TICKET_ATTACHMENT: DOCUMENT
  # 可选：限制谁能传该组；不配则不限角色
  upload-roles:
    DOCUMENT: [STUDENT, STALL_MANAGER, RESTAURANT_MANAGER, GENERAL_MANAGER, SYSTEM_ADMIN]
```

### 5.2 策略模型

```java
/** 类型组策略：一组格式共享同一套大小与下载规则。 */
public record FileGroupPolicy(
        List<String> extensions,
        DataSize maxSize,
        boolean inline
) {
    public boolean allows(String ext) {
        return ext != null && extensions.contains(ext);
    }
}
```

```java
@ConfigurationProperties(prefix = "file")
public class FilePolicyProperties {
    private Map<String, FileGroupPolicy> groups = new LinkedHashMap<>();
    private Map<String, String> bizTypes = new LinkedHashMap<>();
    private Map<String, List<String>> uploadRoles = new LinkedHashMap<>();

    /** 取 bizType 对应的组；未配置时返回 null，由调用方拒绝。 */
    public FileGroupPolicy policyOf(String bizType) {
        String group = bizTypes.get(bizType);
        return group == null ? null : groups.get(group);
    }
}
```

### 5.3 识别与授权拆开

```java
/** 魔数识别结果：只回答「真实格式是什么」，不回答「允不允许」。 */
public record DetectedFormat(String ext, String contentType) {
}
```

```java
public DetectedFormat detect(byte[] content) {
    if (content == null || content.length == 0) {
        return null;
    }
    if (startsWith(content, MAGIC_JPEG, 0)) return new DetectedFormat("jpg", "image/jpeg");
    if (startsWith(content, MAGIC_PNG, 0)) return new DetectedFormat("png", "image/png");
    if (startsWith(content, MAGIC_GIF, 0)) return new DetectedFormat("gif", "image/gif");
    if (content.length >= 12 && startsWith(content, MAGIC_RIFF, 0)
            && startsWith(content, MAGIC_WEBP, 8)) return new DetectedFormat("webp", "image/webp");
    // PDF：%PDF-，只需前 5 字节
    if (startsWith(content, MAGIC_PDF, 0)) return new DetectedFormat("pdf", "application/pdf");
    return null;
}
```

### 5.4 上传处按组校验

```java
FileGroupPolicy policy = properties.policyOf(bizType);
if (policy == null) {
    throw new BusinessException(CommonErrorCode.BAD_REQUEST, "不支持的业务类型");
}
if (file.getSize() > policy.maxSize().toBytes()) {
    throw new BusinessException(CommonErrorCode.BAD_REQUEST,
            "文件大小超过 " + policy.maxSize().toMegabytes() + "MB 限制");
}
DetectedFormat format = fileTypeValidator.detect(content);
if (format == null || !policy.allows(format.ext())) {
    throw new BusinessException(CommonErrorCode.BAD_REQUEST,
            "该业务类型不支持此文件格式，允许：" + String.join("/", policy.extensions()));
}
```

### 5.5 下载头分流

```java
String disposition = policy != null && policy.inline() ? "inline" : "attachment";
headers.set(HttpHeaders.CONTENT_DISPOSITION,
        disposition + "; filename=\"" + safeFileName(fileContent.getOriginalName()) + "\"");
headers.set("X-Content-Type-Options", "nosniff");
```

`policy` 从文件的 `bizType` 反查。历史数据里的 `bizType` 都在映射表内，查不到时按 `attachment` 处理——宁可让图片变成下载，也不能让文档内联执行。

---

## 6. 跨服务影响

| 位置 | 影响 | 阶段 |
|---|---|---|
| `common-web` `ManagedImageClient:68-71` | 图片 MIME 硬编码，不改造则新类型永远引用不了 | 3 |
| `FileBindingInternalController.BindingMeta` | 需要回传 `fileGroup`，供调用方比对 | 3 |
| `common-web` `FileReferences` | 无影响，仍是 32 位十六进制键 | — |
| `user-service` / `product-service` / `comment-service` | 构造调用加一个 `IMAGE` 参数，行为不变 | 3 |
| 网关 | 大文件流式转发，需确认 `spring.codec.max-in-memory-size` 与超时不卡；建议在上线前用 20MB 文件实测 | 2 |
| `file_db` | 表结构不动，索引够用 | — |
| 审计 | 上传/删除都属于管理动作，`file-service` 现在没有 `ManagementAuditLogger` 调用，是否补一条 `FILE_DELETE` 待定 | 3 之后 |

---

## 7. 验证清单

按阶段勾，不通过不进下一阶段。

**阶段 1**
- [ ] 4 种图片上传成功，返回的 URL 可直接 `<img>` 显示
- [ ] 同内容二次上传命中秒传，磁盘无新增文件
- [ ] 删除后引用计数归零才回收物理文件
- [ ] 6MB 图片被拒，提示含「5MB」
- [ ] `.exe` 改名为 `.jpg` 被拒
- [ ] `../../etc/passwd` 形式的对象键被 `resolveSafely` 拒绝

**阶段 2**
- [ ] 20MB PDF（`TICKET_ATTACHMENT`）上传成功，下载时 `Content-Disposition: attachment`
- [ ] 同一 PDF 用 `USER_AVATAR` 上传被拒，提示列出允许格式
- [ ] 图片下载仍为 `inline`
- [ ] 未知 `bizType`（如 `FOO`）上传被拒
- [ ] 21MB 文件被拒，提示该组上限；26MB 被容器拒，错误可读
- [ ] 历史数据的图片仍能正常显示（`bizType` 反查策略成功）

**阶段 3**
- [ ] 文档 key 填头像被拒
- [ ] 他人上传的 key 被拒（403）
- [ ] `bizRef` 不匹配被拒

**上线前**
- [ ] 经网关上传 20MB 文件成功，无超时、无内存溢出
- [ ] 磁盘剩余空间检查与告警阈值已配置

---

## 8. 风险与回滚

| 风险 | 后果 | 处置 |
|---|---|---|
| 放开 PDF 但漏改 `Content-Disposition` | 浏览器内联打开 PDF，可执行内嵌 JS | D3 与类型放开同提交；上线前专门验证响应头 |
| `multipart` 上限抬到 25MB | 所有上传路径的 DoS 面变大（内存/磁盘） | 开启 `file-size-threshold` 走磁盘临时文件；加单用户上传频率限制 |
| 本地磁盘被大文件打满 | 所有服务不可用 | 磁盘水位告警 + 定期清理 `is_deleted=1` 且引用为零的残留 |
| 未知 `bizType` 改为拒绝 | 若有旧客户端传了未登记的值，上传会失败 | 上线前用日志统计近 30 天实际出现的 `bizType`，全部登记 |
| `DOCUMENT` 组不配 `upload-roles` | 任何登录用户可传 20MB PDF | 阶段 2 必须同时配，不能留空 |

**回滚**：阶段 1、2 全部是配置与代码，回滚即回退提交；数据库无结构变更，无需数据修复。唯一需要人工处理的是已经上传的 PDF——回退后它们的 `bizType` 仍在映射表里，只是无法再新增，历史文件仍可下载（按 `attachment`）。

---

## 9. 明确不做

| 不做 | 原因 |
|---|---|
| 放开 SVG | SVG 可以内嵌 `<script>`，`inline` 打开即存储型 XSS。要支持必须走独立域名 + `Content-Security-Policy` |
| 放开 HTML / JS / 可执行文件 | 同上，且违反基本安全常识 |
| 放开 docx / xlsx | 与 zip 魔数无法区分，需要解析 OOXML，成本与攻击面都高 |
| 放开压缩包 | zip bomb（解压膨胀）需要额外的解压限额，本期不做 |
| 病毒扫描 | 需要 ClamAV 常驻进程与特征库更新，超出本期范围；放开文档组后应作为下一期的前置条件 |
| 换 MinIO | 触发条件见 D6，现在换会让本期无法验证 |
| 重命名 `ManagedImageClient` | 纯机械替换，等阶段 3 功能稳定后单独提交，不夹在功能改动里 |

---

## 10. 附录：当前魔数表

| 格式 | 魔数 | 偏移 | MIME |
|---|---|---|---|
| JPEG | `FF D8 FF` | 0 | `image/jpeg` |
| PNG | `89 50 4E 47 0D 0A 1A 0A` | 0 | `image/png` |
| GIF | `47 49 46 38`（GIF8） | 0 | `image/gif` |
| WEBP | `52 49 46 46` + `57 45 42 50` | 0 / 8 | `image/webp` |
| PDF（新增） | `25 50 44 46 2D`（`%PDF-`） | 0 | `application/pdf` |

注：WEBP 必须同时满足 RIFF 头与第 8 字节处的 WEBP 标识，仅看 `RIFF` 会把 AVI、WAV 也认成图片。这一点现有实现是对的，改造时不要简化掉。
