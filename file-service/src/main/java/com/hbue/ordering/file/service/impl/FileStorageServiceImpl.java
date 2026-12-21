package com.hbue.ordering.file.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.file.config.FileGroupPolicy;
import com.hbue.ordering.file.config.FilePolicyProperties;
import com.hbue.ordering.file.mapper.FileBlacklistMapper;
import com.hbue.ordering.file.mapper.FileObjectMapper;
import com.hbue.ordering.file.model.FileBlacklistDO;
import com.hbue.ordering.file.model.FileObjectDO;
import com.hbue.ordering.file.model.FileContent;
import com.hbue.ordering.file.service.FileStorageService;
import com.hbue.ordering.file.service.FileUploadQuota;
import com.hbue.ordering.file.storage.DetectedFormat;
import com.hbue.ordering.file.storage.FileStorage;
import com.hbue.ordering.file.storage.FileTypeValidator;
import com.hbue.ordering.file.vo.FileMetaVO;
import com.hbue.ordering.file.vo.FileUploadVO;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 文件存储业务实现。
 *
 * <p>上传流程为：校验非空 → 按业务类型查类型组 → 校验上传角色 → 校验组内大小
 * → 只读文件头做魔数识别 → 流式计算内容摘要 → 按摘要生成存储路径并秒传判断
 * → 流式写盘 → 生成对外文件键 → 落库元数据。存储路径只由内容摘要决定（不含上传日期），
 * 因此同一内容无论何时上传都落到同一对象键，跨天也不会重复存盘。</p>
 *
 * <p>全程不把文件读成字节数组：识别只需要前几十字节，摘要与写盘各自流式读取一遍
 * {@code MultipartFile}（容器已按 {@code file-size-threshold} 落到磁盘临时文件，
 * 重复打开代价很低）。这样 20MB 文档的并发上传只受磁盘与带宽约束，不受堆大小约束。</p>
 *
 * <p>「识别」与「授权」分开：魔数识别是全局的，能认出 pdf 不代表允许上传 pdf；
 * 放行与否由业务类型所属类型组的配置决定。业务类型未登记时直接拒绝，
 * 避免客户端随便填一个字符串就绕过组规则。</p>
 *
 * <p>删除先做逻辑删除；仅当同一对象键已没有任何未删除记录引用时，才回收物理文件，
 * 避免误删仍被其它元数据引用的内容。物理回收失败不会让逻辑删除表现为失败，
 * 残留文件由运维按日志清理。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 *
 * @author order-system
 * @date 2026-10-16
 */
@Service
public class FileStorageServiceImpl extends ServiceImpl<FileObjectMapper, FileObjectDO> implements FileStorageService {

    /**
     * 本地存储介质标识。
     */
    private static final String STORAGE_TYPE_LOCAL = "LOCAL";

    /**
     * 逻辑删除：正常。
     */
    private static final int NOT_DELETED = 0;

    /**
     * 逻辑删除：已删除。
     */
    private static final int DELETED = 1;

    /**
     * 原始文件名最大长度，与 {@code file_objects.original_name VARCHAR(255)} 对齐。
     *
     * <p>超长文件名若不截断，会在落库时抛 DataIntegrityViolationException，
     * 被全局兜底成「系统内部异常」——用户看到的错误与真实原因毫无关系。</p>
     */
    private static final int MAX_ORIGINAL_NAME_LENGTH = 255;

    /**
     * 魔数识别读取的文件头字节数。
     *
     * <p>现有格式最长特征在偏移 8 处、长度 4 字节，32 字节足够覆盖。
     * 将来若加入需要读文件尾的容器格式，需一并调整这里。</p>
     */
    private static final int HEADER_BYTES = 32;

    /**
     * 文本格式校验读取的样本字节数。
     *
     * <p>md/txt 没有魔数，只能按内容是否是可解码文本来判断；读取前 8KB 足以覆盖正常文本，
     * 又不会把 20MB 文档整份读进内存。</p>
     */
    private static final int TEXT_SAMPLE_BYTES = 8192;

    /**
     * 摘要计算的读缓冲大小。
     */
    private static final int DIGEST_BUFFER_BYTES = 8192;

    /**
     * 图片 MIME 前缀。黑名单只针对图片，文档类内容不允许从这里封禁。
     */
    private static final String IMAGE_CONTENT_TYPE_PREFIX = "image/";

    /**
     * 封禁原因列宽，与 {@code file_blacklist.reason VARCHAR(255)} 对齐。
     */
    private static final int MAX_REASON_LENGTH = 255;

    /**
     * 违规处置未填写原因时的统一占位。
     */
    private static final String DEFAULT_MODERATION_REASON = "违规内容处置";

    /**
     * 管理端手动拉黑未填写原因时的统一占位。
     */
    private static final String DEFAULT_MANUAL_REASON = "管理端手动拉黑";

    /**
     * 当前类日志对象。
     */
    private static final Logger log = LoggerFactory.getLogger(FileStorageServiceImpl.class);

    /**
     * 内容摘要算法名。
     */
    private static final String DIGEST_ALGORITHM = "SHA-256";

    /**
     * 十六进制字符表，用于普通循环拼接摘要。
     */
    private static final char[] HEX_CHARS = "0123456789abcdef".toCharArray();

    /**
     * 文件元数据 Mapper。
     */
    private final FileObjectMapper fileObjectMapper;

    /**
     * 文件内容黑名单 Mapper。
     */
    private final FileBlacklistMapper fileBlacklistMapper;

    /**
     * 文件存储介质。
     */
    private final FileStorage fileStorage;

    /**
     * 文件类型校验器。
     */
    private final FileTypeValidator fileTypeValidator;

    /**
     * 文件类型策略：业务类型到类型组、组内格式与大小、组内上传角色。
     */
    private final FilePolicyProperties filePolicyProperties;

    /**
     * 文件访问地址公共前缀。
     */
    private final String publicBaseUrl;

    /**
     * 按用户与自然的上传配额，防止单个账号灌满磁盘。
     */
    private final FileUploadQuota uploadQuota;

    /**
     * 创建文件存储服务。
     *
     * @param fileObjectMapper     文件元数据 Mapper
     * @param fileBlacklistMapper  文件内容黑名单 Mapper
     * @param fileStorage          文件存储介质
     * @param fileTypeValidator    文件类型校验器
     * @param filePolicyProperties 文件类型策略配置
     * @param uploadQuota          上传配额校验器
     * @param publicBaseUrl        文件访问地址公共前缀
     */
    public FileStorageServiceImpl(
            FileObjectMapper fileObjectMapper,
            FileBlacklistMapper fileBlacklistMapper,
            FileStorage fileStorage,
            FileTypeValidator fileTypeValidator,
            FilePolicyProperties filePolicyProperties,
            FileUploadQuota uploadQuota,
            @Value("${file.public-base-url}") String publicBaseUrl
    ) {
        this.fileObjectMapper = fileObjectMapper;
        this.fileBlacklistMapper = fileBlacklistMapper;
        this.fileStorage = fileStorage;
        this.fileTypeValidator = fileTypeValidator;
        this.filePolicyProperties = filePolicyProperties;
        this.uploadQuota = uploadQuota;
        this.publicBaseUrl = publicBaseUrl;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional
    public FileUploadVO upload(
            MultipartFile file,
            String bizType,
            Long bizRef,
            Long uploaderId,
            List<String> roles
    ) {
        // 文件必须存在且携带内容；大小上限按类型组判定，不在这里用全局常量。
        requireNotEmpty(file);

        // 业务类型必须已登记：未登记的类型没有组规则，不能猜测着放行。
        String resolvedBizType = requireRegisteredBizType(bizType);
        FileGroupPolicy policy = filePolicyProperties.policyOf(resolvedBizType);

        // 类型组可限定上传角色，用于挡住普通账号上传大体积文档。
        requireUploadRole(resolvedBizType, roles);

        // 大小上限由类型组决定，且排在任何读取之前，避免把超限文件读进内存。
        requireSizeWithin(file, policy);

        // 配额检查必须在读内容和写盘之前：超限请求不能产生任何磁盘写入。
        uploadQuota.reserve(uploaderId, file.getSize());

        // 只读文件头做识别：现有格式的特征都在前 12 字节内，无需整份内容。
        // 魔数识别不到时，仅对组内允许的 md/txt 追加文本校验。
        DetectedFormat format = detectFormat(file, policy);

        // 先识别真实格式，再与类型组允许列表比对；识别不等于授权。
        requireAllowedFormat(format, policy);

        // 识别结果已带 MIME，无需再按扩展名二次推断。
        String fileExt = format.ext();
        String contentType = format.contentType();

        // 流式计算内容摘要，作为存储路径与去重依据。
        String sha256 = computeSha256(file);

        // 按摘要拼出存储路径，路径只含服务端生成的摘要，不含用户输入与上传日期。
        String objectKey = buildObjectKey(sha256, fileExt);

        // 内容黑名单拦截：封禁按对象键（内容）生效，同一内容换文件键、换业务位都进不来。
        // 放在秒传判断之前：被封内容连查库跳过写盘的机会都不该有。
        requireContentNotBanned(objectKey);

        // 同一内容已存在时跳过写盘（秒传），否则流式写入存储介质。
        if (!fileStorage.exists(objectKey)) {
            storeContent(file, objectKey);
        }

        // 生成对外文件键，去掉 UUID 中的横线。
        String fileKey = generateFileKey();

        // 组装文件元数据对象。
        FileObjectDO fileObject = new FileObjectDO();
        fileObject.setFileKey(fileKey);
        // 落库时写入已校验过的业务类型，不再二次解析。
        fileObject.setBizType(resolvedBizType);
        fileObject.setBizRef(bizRef);
        fileObject.setStorageType(STORAGE_TYPE_LOCAL);
        fileObject.setObjectKey(objectKey);
        fileObject.setOriginalName(resolveOriginalName(file));
        fileObject.setFileExt(fileExt);
        fileObject.setContentType(contentType);
        // 容器报告的字节数即实际写入的字节数，与流式摘要读到的长度一致。
        fileObject.setFileSize(file.getSize());
        fileObject.setSha256(sha256);
        fileObject.setUploaderId(uploaderId);
        fileObject.setIsDeleted(NOT_DELETED);

        // 落库文件元数据。
        fileObjectMapper.insert(fileObject);

        // 返回包含访问地址的上传结果。
        return toUploadVO(fileObject);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public FileMetaVO getMeta(String fileKey) {
        // 查询未删除的文件记录，不存在按 404 语义处理。
        FileObjectDO fileObject = requireActiveFile(fileKey);
        return toMetaVO(fileObject);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public FileContent loadContent(String fileKey) {
        // 查询未删除的文件记录，不存在按 404 语义处理。
        FileObjectDO fileObject = requireActiveFile(fileKey);

        // 全局封禁拦截：封禁按内容（对象键）生效，头像、评论图、档口/菜品/餐厅图等
        // 所有引用同一内容的文件键都必须同步停止加载，否则只封来源键挡不住其它引用。
        requireContentNotBannedForRead(fileObject.getObjectKey());

        // 打开内容流；文件缺失时在这里失败，控制器仍能返回 404。
        InputStream contentStream = fileStorage.loadStream(fileObject.getObjectKey());

        // 是否内联由业务类型所属类型组决定：图片内联，文档强制下载。
        FileGroupPolicy policy = filePolicyProperties.policyOf(fileObject.getBizType());

        // 历史数据的业务类型都在映射内；查不到时按下载处理——宁可让图片变成下载，
        // 也不能让文档在浏览器里内联执行。
        boolean inline = policy != null && policy.isInline();

        // 组装内容载体，供内容接口设置响应头并写出流。
        return new FileContent(
                contentStream,
                fileObject.getContentType(),
                fileObject.getOriginalName(),
                fileObject.getFileSize() == null ? 0L : fileObject.getFileSize(),
                inline
        );
    }

    /**
     * 删除文件：先逻辑删除，再按引用情况回收物理文件。
     *
     * <p>同一对象键可能被多条元数据记录引用（相同内容重复上传）。因此逻辑删除后必须回查
     * 是否还有未删除记录引用该对象键，只有引用数为零时才删除物理文件；否则保留文件，
     * 让其它记录继续可读。</p>
     *
     * <p>并发边界：上传端先判断文件是否存在再决定写盘，若其判断恰好发生在本次回收之前，
     * 并发的同内容上传可能短暂指向已回收的文件。该窗口极小，且内容寻址保证再次上传同一
     * 内容即可自愈（文件不存在时会重新写盘）；为控制改动范围，这里不引入跨表引用计数。</p>
     */
    @Override
    @Transactional
    public void delete(String fileKey, Long operatorId, boolean systemAdmin) {
        // 查询未删除的文件记录，不存在按 404 语义处理。
        FileObjectDO fileObject = requireActiveFile(fileKey);

        // 非本人且非系统管理员不允许删除，返回 403 语义。
        boolean owner = fileObject.getUploaderId() != null
                && fileObject.getUploaderId().equals(operatorId);
        if (!owner && !systemAdmin) {
            throw new BusinessException(
                    CommonErrorCode.FORBIDDEN,
                    "无权删除该文件"
            );
        }

        // 先做逻辑删除：元数据立即不可见，后续物理回收失败也不会把文件暴露给业务。
        logicalDeleteAndRecycle(fileObject, fileKey);
    }

    /**
     * {@inheritDoc}
     *
     * <p>封禁语义按「内容」生效：把文件的 {@code object_key}（SHA-256 摘要派生）写入
     * 黑名单，此后无论用什么文件键、上传到哪个业务位，同一内容都会被上传拦截拒绝；
     * 已有引用在 {@link #loadContent(String)} 中同样被拒绝，所有图片位同步失效。</p>
     *
     * <p>证据与物理文件：封禁只把来源文件键逻辑删除，不再回收物理文件。管理端列表与
     * 预览依赖原文件辨认误封，回收会让「封错了」变成无法挽回。正常删除路径检测到
     * 生效中的黑名单时也会跳过物理回收，避免管理员先删引用再把证据删掉。</p>
     *
     * <p>幂等与并发：同一对象键已有生效记录时直接返回原记录，不覆盖首次封禁证据；
     * 已解封记录重新拉黑时更新为生效并刷新证据。插入撞唯一索引说明并发封禁已成功，
     * 回查后返回赢家记录，不把并发当成业务失败。</p>
     */
    @Override
    @Transactional
    public Long banContent(String fileKey, String reason, Long operatorId, String source) {
        // 文件键缺失无法定位内容，直接拒绝。
        if (fileKey == null || fileKey.isBlank()) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "文件键不能为空"
            );
        }

        // 手动拉黑只针对图片；文档类内容不应出现在图片黑名单里。
        String normalizedSource = normalizeBanSource(source);
        String normalizedReason = normalizeBanReason(reason, normalizedSource);

        // 来源文件键对应的记录可能已被逻辑删除（重复拉黑、处置后再次确认），
        // 因此这里不筛 is_deleted：要的是证据快照，而不是「可访问文件」。
        FileObjectDO fileObject = selectFileByKeyIncludingDeleted(fileKey);
        if (fileObject == null) {
            // 文件元数据都不存在时，只有历史黑名单记录还能证明这次封禁做过；
            // 有记录按幂等成功返回，没有记录才按 404 处理。
            FileBlacklistDO existing = selectBlacklistBySourceFileKey(fileKey);
            if (existing != null) {
                return existing.getId();
            }
            throw new BusinessException(
                    CommonErrorCode.NOT_FOUND,
                    "文件不存在"
            );
        }

        // 黑名单只收图片：非图片内容没有可辨认的预览价值，也不属于本治理能力范围。
        requireImageContent(fileObject);

        // 按对象键查黑名单记录（含已解封），决定插入还是重新启用。
        FileBlacklistDO existing = selectBlacklistByObjectKey(fileObject.getObjectKey());
        Long blacklistId;
        if (existing == null) {
            blacklistId = insertBlacklist(fileObject, normalizedReason, operatorId, normalizedSource);
        } else if (Integer.valueOf(FileBlacklistDO.STATUS_REVOKED).equals(existing.getStatus())) {
            // 解封后再次拉黑：恢复生效并刷新证据，保留原记录主键方便前端与审计引用。
            reactivateBlacklist(existing.getId(), fileObject, normalizedReason, operatorId, normalizedSource);
            blacklistId = existing.getId();
        } else {
            // 已生效：不覆盖首次证据（首次处置的文件键与上传者才是溯源对象）。
            blacklistId = existing.getId();
        }

        // 只逻辑删除来源文件键，物理文件保留作为证据；其它同内容引用仍在，
        // 但 loadContent 会按黑名单统一拒绝，用户侧看到的效果是全部失效。
        logicalDeleteOnly(fileObject.getFileKey());
        return blacklistId;
    }

    /**
     * 插入黑名单记录并返回主键。
     *
     * <p>并发封禁同一内容时唯一索引会拦住后到者；此时回查赢家记录返回，不把
     * 并发重复当成失败。若回查仍为空（极端情况：赢家事务尚未提交），把原始异常
     * 抛出，让调用方重试，而不是返回一个不存在的 id。</p>
     *
     * @param fileObject 来源文件元数据
     * @param reason     规范化后的原因
     * @param operatorId 操作者
     * @param source     来源
     * @return 黑名单记录主键
     */
    private Long insertBlacklist(FileObjectDO fileObject, String reason, Long operatorId, String source) {
        FileBlacklistDO blacklist = new FileBlacklistDO();
        blacklist.setObjectKey(fileObject.getObjectKey());
        blacklist.setSourceFileKey(fileObject.getFileKey());
        blacklist.setBizType(fileObject.getBizType());
        blacklist.setBizRef(fileObject.getBizRef());
        blacklist.setUploaderId(fileObject.getUploaderId());
        blacklist.setOriginalName(fileObject.getOriginalName());
        blacklist.setContentType(fileObject.getContentType());
        blacklist.setFileSize(fileObject.getFileSize());
        blacklist.setReason(reason);
        blacklist.setOperatorId(operatorId);
        blacklist.setSource(source);
        blacklist.setStatus(FileBlacklistDO.STATUS_ACTIVE);

        try {
            fileBlacklistMapper.insert(blacklist);
            return blacklist.getId();
        } catch (DuplicateKeyException exception) {
            FileBlacklistDO winner = selectBlacklistByObjectKey(fileObject.getObjectKey());
            if (winner == null) {
                throw exception;
            }
            return winner.getId();
        }
    }

    /**
     * 把已解封记录重新置为生效，并用最新来源刷新证据快照。
     *
     * <p>只更新仍处于已解封状态的行：并发下若另一个请求已重新拉黑，条件不命中，
     * 保持首次重新启用时的证据，避免两个请求互相覆盖。</p>
     *
     * @param id         黑名单记录主键
     * @param fileObject 来源文件元数据
     * @param reason     规范化后的原因
     * @param operatorId 操作者
     * @param source     来源
     */
    private void reactivateBlacklist(Long id, FileObjectDO fileObject, String reason,
                                     Long operatorId, String source) {
        UpdateWrapper<FileBlacklistDO> update = new UpdateWrapper<>();
        update.eq("id", id)
                .eq("status", FileBlacklistDO.STATUS_REVOKED)
                .set("status", FileBlacklistDO.STATUS_ACTIVE)
                .set("source_file_key", fileObject.getFileKey())
                .set("biz_type", fileObject.getBizType())
                .set("biz_ref", fileObject.getBizRef())
                .set("uploader_id", fileObject.getUploaderId())
                .set("original_name", fileObject.getOriginalName())
                .set("content_type", fileObject.getContentType())
                .set("file_size", fileObject.getFileSize())
                .set("reason", reason)
                .set("operator_id", operatorId)
                .set("source", source)
                .set("revoked_by", null)
                .set("revoked_at", null);
        fileBlacklistMapper.update(null, update);
    }

    /**
     * 逻辑删除指定文件键，不回收物理文件。
     *
     * <p>封禁专用：物理文件必须保留作为证据，解封后还要恢复引用，因此不能走
     * {@link #logicalDeleteAndRecycle(FileObjectDO, String)} 的引用计数回收逻辑。</p>
     *
     * @param fileKey 对外文件键
     */
    private void logicalDeleteOnly(String fileKey) {
        UpdateWrapper<FileObjectDO> update = new UpdateWrapper<>();
        update.eq("file_key", fileKey)
                .eq("is_deleted", NOT_DELETED)
                .set("is_deleted", DELETED);
        fileObjectMapper.update(null, update);
    }

    /**
     * 逻辑删除文件记录并按引用情况回收物理文件。
     *
     * <p>普通删除路径：先置 {@code is_deleted} 让元数据立即不可见，再回查同一对象键的
     * 未删除引用数，引用数为零且内容不在生效黑名单中时才删除物理文件。物理回收失败
     * 只记日志不回滚——逻辑删除已生效，残留文件可按日志与对象键人工清理。</p>
     *
     * @param fileObject 已查出的未删除文件元数据
     * @param fileKey    对外文件键
     */
    private void logicalDeleteAndRecycle(FileObjectDO fileObject, String fileKey) {
        // 条件带上 is_deleted=NOT_DELETED：并发删除时只有一方真正改到行，天然幂等。
        UpdateWrapper<FileObjectDO> update = new UpdateWrapper<>();
        update.eq("file_key", fileKey)
                .eq("is_deleted", NOT_DELETED)
                .set("is_deleted", DELETED);
        fileObjectMapper.update(null, update);

        // 回查同一对象键的未删除引用数，仍有引用时物理文件必须保留。
        Long activeReferences = fileObjectMapper.selectCount(
                new QueryWrapper<FileObjectDO>()
                        .eq("object_key", fileObject.getObjectKey())
                        .eq("is_deleted", NOT_DELETED)
        );
        if (activeReferences == null || activeReferences > 0L) {
            return;
        }

        // 内容仍在生效中的黑名单里时，物理文件是唯一证据，不能回收：
        // 管理端预览、误封复核和解封恢复都依赖它，删掉就再也找不回来。
        if (countActiveBans(fileObject.getObjectKey()) > 0L) {
            log.info("内容处于生效中的黑名单，保留物理文件作为证据，objectKey={}",
                    fileObject.getObjectKey());
            return;
        }

        try {
            // 没有任何未删除记录引用时才回收物理文件；介质实现本身幂等，重复调用安全。
            fileStorage.delete(fileObject.getObjectKey());
        } catch (RuntimeException exception) {
            // 逻辑删除已经生效，物理回收失败只记录日志：不能把一次成功的删除操作报成失败，
            // 残留文件可按日志与对象键人工清理。
            log.warn("孤立文件物理回收失败，objectKey={}", fileObject.getObjectKey(), exception);
        }
    }

    /**
     * 校验内容未命中黑名单。
     *
     * <p>黑名单按对象键（内容）生效：被封内容换文件键、换业务位重新上传都会在这里被拒。
     * 返回 403 语义并在文案里说明是内容被平台封禁，让用户明白换格式重传没有意义
     * （内容不变则摘要不变）。查询与插入的先后无所谓正确性：并发窗口内刚刚封禁的
     * 内容最多多存活一次上传，唯一索引保证黑名单本身不会重复。</p>
     *
     * @param objectKey 内容对象键
     * @throws BusinessException 内容已被封禁时抛出
     */
    private void requireContentNotBanned(String objectKey) {
        // 只有生效中的记录才拦截；已解封记录保留在表里用于追溯，不能继续拦上传。
        if (countActiveBans(objectKey) > 0L) {
            throw new BusinessException(
                    CommonErrorCode.FORBIDDEN,
                    "该文件内容已被平台封禁，无法上传"
            );
        }
    }

    /**
     * 校验内容未被封禁，供读取接口使用。
     *
     * <p>上传拦截只挡未来，已散落在头像、评论、餐厅/档口/菜品等业务字段里的文件键
     * 仍在被页面引用。读取时统一按对象键查一次黑名单，才能让同一份违规内容在所有
     * 位置同时消失，而不是只挡住重新上传。</p>
     *
     * @param objectKey 内容对象键
     * @throws BusinessException 内容处于生效中的黑名单时抛出
     */
    private void requireContentNotBannedForRead(String objectKey) {
        if (countActiveBans(objectKey) > 0L) {
            throw new BusinessException(
                    CommonErrorCode.FORBIDDEN,
                    "该内容已被平台封禁，无法访问"
            );
        }
    }

    /**
     * 统计对象键在生效中的黑名单记录数。
     *
     * @param objectKey 内容对象键
     * @return 生效中的记录数；查询异常由全局异常处理，不在这里吞掉
     */
    private long countActiveBans(String objectKey) {
        Long count = fileBlacklistMapper.selectCount(
                new QueryWrapper<FileBlacklistDO>()
                        .eq("object_key", objectKey)
                        .eq("status", FileBlacklistDO.STATUS_ACTIVE)
        );
        return count == null ? 0L : count;
    }

    /**
     * 按文件键查询文件记录，包含已逻辑删除的行。
     *
     * <p>封禁需要读取已删除行的证据快照，因此不能复用只查未删除记录的
     * {@link #requireActiveFile(String)}。同一文件键理论上只对应一条记录，
     * 仍按主键倒序取一条，避免历史脏数据导致唯一性例外。</p>
     *
     * @param fileKey 对外文件键
     * @return 文件记录；不存在时返回 null
     */
    private FileObjectDO selectFileByKeyIncludingDeleted(String fileKey) {
        return fileObjectMapper.selectOne(
                new QueryWrapper<FileObjectDO>()
                        .eq("file_key", fileKey)
                        .orderByDesc("file_id")
                        .last("LIMIT 1")
        );
    }

    /**
     * 按对象键查询黑名单记录（含已解封）。
     *
     * @param objectKey 内容对象键
     * @return 黑名单记录；不存在时返回 null
     */
    private FileBlacklistDO selectBlacklistByObjectKey(String objectKey) {
        return fileBlacklistMapper.selectOne(
                new QueryWrapper<FileBlacklistDO>().eq("object_key", objectKey)
        );
    }

    /**
     * 按来源文件键查询黑名单记录（含已解封）。
     *
     * <p>用于文件元数据已不存在时的幂等判断：只要这条文件键曾触发过封禁，
     * 再次封禁就按成功返回，而不是因为原文件被删而报 404。</p>
     *
     * @param fileKey 来源文件键
     * @return 最近一条黑名单记录；不存在时返回 null
     */
    private FileBlacklistDO selectBlacklistBySourceFileKey(String fileKey) {
        return fileBlacklistMapper.selectOne(
                new QueryWrapper<FileBlacklistDO>()
                        .eq("source_file_key", fileKey)
                        .orderByDesc("id")
                        .last("LIMIT 1")
        );
    }

    /**
     * 校验文件是图片。
     *
     * <p>MIME 在上传时由魔数识别后落库，这里直接使用可信值；历史数据或异常数据
     * 缺失 MIME 时按「不是图片」拒绝，不猜测放行。</p>
     *
     * @param fileObject 文件元数据
     * @throws BusinessException 内容不是图片时抛出
     */
    private void requireImageContent(FileObjectDO fileObject) {
        String contentType = fileObject.getContentType();
        if (contentType == null || !contentType.toLowerCase(Locale.ROOT).startsWith(IMAGE_CONTENT_TYPE_PREFIX)) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "只有图片可以加入图片黑名单"
            );
        }
    }

    /**
     * 规范化封禁来源。
     *
     * <p>只接受两个已知来源；空值按违规处置处理，未知值同样回落到违规处置，
     * 避免内部调用方误传字符串把管理端筛选打乱。</p>
     *
     * @param source 原始来源
     * @return 规范化后的来源
     */
    private String normalizeBanSource(String source) {
        if (source != null && FileBlacklistDO.SOURCE_ADMIN_MANUAL.equals(source.trim())) {
            return FileBlacklistDO.SOURCE_ADMIN_MANUAL;
        }
        return FileBlacklistDO.SOURCE_MODERATION;
    }

    /**
     * 规范化封禁原因：去空白、按来源补占位、按列宽截断。
     *
     * <p>原因为空不能让审计字段看起来像没写；超长会撞列宽被兜底成 500，
     * 因此在这里按码点截断到 255，避免切断代理对。</p>
     *
     * @param reason 原始原因
     * @param source 规范化后的来源
     * @return 规范化后的原因
     */
    private String normalizeBanReason(String reason, String source) {
        String normalized = reason == null ? "" : reason.trim();
        if (normalized.isEmpty()) {
            normalized = FileBlacklistDO.SOURCE_ADMIN_MANUAL.equals(source)
                    ? DEFAULT_MANUAL_REASON
                    : DEFAULT_MODERATION_REASON;
        }
        if (normalized.codePointCount(0, normalized.length()) <= MAX_REASON_LENGTH) {
            return normalized;
        }
        return normalized.substring(0, normalized.offsetByCodePoints(0, MAX_REASON_LENGTH));
    }

    /**
     * 校验上传文件非空且携带内容。
     *
     * @param file 上传文件
     * @throws BusinessException 文件为空时抛出
     */
    private void requireNotEmpty(MultipartFile file) {
        // 文件对象不能为空，且必须携带内容。
        if (file == null || file.isEmpty()) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "上传文件不能为空"
            );
        }
    }

    /**
     * 解析并校验业务类型。
     *
     * <p>必须显式声明业务类型。原实现留空时回落到 {@link FilePolicyProperties#DEFAULT_BIZ_TYPE}
     * （OTHER），而 OTHER 属于 IMAGE 组，等于任何登录用户不传 bizType 就能上传图片；
     * 文件读取又是匿名的，配合起来就是免费图床。学生端与管理端当前都已显式传值，
     * 直接拒绝空值不会破坏现有调用。</p>
     *
     * <p>非空但未登记的类型同样拒绝：未登记类型没有组规则，不能靠猜测放行。</p>
     *
     * @param bizType 请求中的业务类型
     * @return 已登记的最终业务类型
     * @throws BusinessException 业务类型为空或未登记时抛出
     */
    private String requireRegisteredBizType(String bizType) {
        // 空业务类型不再回落到 OTHER，直接拒绝，避免无归属图片无限上传。
        if (bizType == null || bizType.isBlank()) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "请指定上传业务类型"
            );
        }

        // 去空白后按登记表校验，避免多余空格导致「已登记却被判未登记」。
        String candidate = bizType.trim();
        if (filePolicyProperties.policyOf(candidate) == null) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "不支持的业务类型"
            );
        }
        return candidate;
    }

    /**
     * 校验当前账号的角色允许上传该业务类型。
     *
     * @param bizType 业务类型
     * @param roles   当前账号的角色编码
     * @throws BusinessException 角色不在该类型组允许列表内时抛出
     */
    private void requireUploadRole(String bizType, List<String> roles) {
        // 未配置角色限制的组对全部登录用户开放。
        if (filePolicyProperties.allowsUpload(bizType, roles)) {
            return;
        }
        throw new BusinessException(
                CommonErrorCode.FORBIDDEN,
                "当前账号无权上传该类型文件"
        );
    }

    /**
     * 校验文件大小未超过类型组上限。
     *
     * <p>容器层的 {@code multipart.max-file-size} 只是兜底，按最大组设置；
     * 真正的分级限制在这里，否则 20MB 的 PDF 会被 5MB 的容器限制提前拒绝。</p>
     *
     * @param file   上传文件
     * @param policy 类型组策略
     * @throws BusinessException 超出该组上限时抛出
     */
    private void requireSizeWithin(MultipartFile file, FileGroupPolicy policy) {
        // 策略缺失说明配置与校验脱节，按服务端错误处理，不猜测放行。
        if (policy == null) {
            throw new BusinessException(
                    CommonErrorCode.INTERNAL_ERROR,
                    "文件类型策略缺失"
            );
        }

        // 超过该组上限时提示具体额度，便于用户自行压缩或改用其它格式。
        if (file.getSize() > policy.getMaxSize().toBytes()) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "文件大小超过 " + policy.getMaxSize().toMegabytes() + "MB 限制"
            );
        }
    }

    /**
     * 校验识别出的格式在该类型组允许列表内。
     *
     * @param format 魔数识别结果
     * @param policy 类型组策略
     * @throws BusinessException 无法识别或格式不在组内时抛出
     */
    private void requireAllowedFormat(DetectedFormat format, FileGroupPolicy policy) {
        // 策略缺失时不放行。
        if (policy == null) {
            throw new BusinessException(
                    CommonErrorCode.INTERNAL_ERROR,
                    "文件类型策略缺失"
            );
        }

        // 识别失败：内容不属于任何已支持格式，即使扩展名伪装成图片也无法通过。
        if (format == null) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "文件内容无法识别，" + supportedFormatMessage(policy)
            );
        }

        // 识别成功但该组不允许，例如把 PDF 传到只收图片的头像类型。
        if (!policy.allows(format.ext())) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    supportedFormatMessage(policy)
            );
        }
    }

    /**
     * 拼出「该类型支持什么」的提示文案。
     *
     * <p>配置了组中文名时给出更贴近用户的说法（如「仅支持图片」），
     * 否则退回列出扩展名。</p>
     *
     * @param policy 类型组策略
     * @return 提示文案
     */
    private String supportedFormatMessage(FileGroupPolicy policy) {
        // 扩展名用斜杠连接，与既有提示风格保持一致。
        String extensions = String.join("/", policy.getExtensions());

        // 有中文名时说明类型语义，用户更容易理解为什么被拒。
        if (policy.getLabel() != null && !policy.getLabel().isBlank()) {
            return "该业务类型仅支持" + policy.getLabel() + "（" + extensions + "）";
        }
        return "该业务类型不支持此文件格式，允许：" + extensions;
    }

    /**
     * 读取上传文件的头部字节用于魔数识别。
     *
     * @param file 上传文件
     * @return 文件头字节，不足 {@link #HEADER_BYTES} 时返回实际长度
     * @throws BusinessException 读取失败时抛出
     */
    private byte[] readHeader(MultipartFile file) {
        try (InputStream inputStream = file.getInputStream()) {
            // 只取固定长度前缀，不把整份内容读进内存。
            return inputStream.readNBytes(HEADER_BYTES);
        } catch (IOException exception) {
            throw new BusinessException(
                    CommonErrorCode.INTERNAL_ERROR,
                    "读取上传文件失败"
            );
        }
    }

    /**
     * 识别上传文件的真实格式。
     *
     * <p>顺序固定：先按魔数识别二进制格式，识别不到再尝试文本校验。这样 PDF 即使被改名成
     * {@code .txt} 也会按 PDF 处理，从而被不允许 PDF 的类型组拒绝，而不是当成纯文本放行。</p>
     *
     * @param file   上传文件
     * @param policy 业务类型所属的类型组策略，可为 null
     * @return 识别结果；无法识别或文本校验失败时返回 null，由调用方拒绝
     */
    private DetectedFormat detectFormat(MultipartFile file, FileGroupPolicy policy) {
        // 现有格式的特征都在前 32 字节内，先做廉价的二进制识别。
        DetectedFormat binary = fileTypeValidator.detect(readHeader(file));
        if (binary != null) {
            return binary;
        }

        // 文本格式只对组内明确允许的扩展名生效；其余未知内容仍返回 null 由调用方拒绝。
        if (policy == null) {
            return null;
        }
        String extension = originalExtension(file.getOriginalFilename());
        if (!fileTypeValidator.isTextExtension(extension) || !policy.allows(extension)) {
            return null;
        }
        return fileTypeValidator.detectText(readSample(file), extension);
    }

    /**
     * 读取文件前部样本用于文本校验。
     *
     * @param file 上传文件
     * @return 最多 {@link #TEXT_SAMPLE_BYTES} 字节的样本
     * @throws BusinessException 读取失败时抛出
     */
    private byte[] readSample(MultipartFile file) {
        try (InputStream inputStream = file.getInputStream()) {
            return inputStream.readNBytes(TEXT_SAMPLE_BYTES);
        } catch (IOException exception) {
            throw new BusinessException(
                    CommonErrorCode.INTERNAL_ERROR,
                    "读取上传文件失败"
            );
        }
    }

    /**
     * 提取原始文件名的小写扩展名。
     *
     * <p>扩展名只用于判断是否进入文本校验分支，最终格式仍以校验结果为准；
     * 文件名没有扩展名或只有结尾的点时返回 null。</p>
     *
     * @param originalName 原始文件名，可为空
     * @return 小写扩展名，无法提取时返回 null
     */
    private String originalExtension(String originalName) {
        if (originalName == null) {
            return null;
        }
        int index = originalName.lastIndexOf('.');
        if (index < 0 || index == originalName.length() - 1) {
            return null;
        }
        return originalName.substring(index + 1).trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 以流的方式计算上传内容的 SHA-256 摘要。
     *
     * @param file 上传文件
     * @return 64 位小写十六进制摘要
     * @throws BusinessException 算法不可用或读取失败时抛出
     */
    private String computeSha256(MultipartFile file) {
        MessageDigest digest;
        try {
            // 使用 SHA-256 计算内容摘要。
            digest = MessageDigest.getInstance(DIGEST_ALGORITHM);
        } catch (NoSuchAlgorithmException exception) {
            throw new BusinessException(
                    CommonErrorCode.INTERNAL_ERROR,
                    "内容摘要计算失败"
            );
        }

        byte[] buffer = new byte[DIGEST_BUFFER_BYTES];
        try (InputStream inputStream = file.getInputStream()) {
            // 分块读取并累积摘要，内存占用与文件大小无关。
            int read;
            while ((read = inputStream.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        } catch (IOException exception) {
            throw new BusinessException(
                    CommonErrorCode.INTERNAL_ERROR,
                    "读取上传文件失败"
            );
        }

        return toHex(digest.digest());
    }

    /**
     * 将上传内容以流的方式写入存储介质。
     *
     * @param file      上传文件
     * @param objectKey 目标对象键
     * @throws BusinessException 打开读取流失败时抛出
     */
    private void storeContent(MultipartFile file, String objectKey) {
        try (InputStream inputStream = file.getInputStream()) {
            // 介质负责落盘，此处只提供流；流的关闭由本方法保证。
            fileStorage.store(objectKey, inputStream);
        } catch (IOException exception) {
            throw new BusinessException(
                    CommonErrorCode.INTERNAL_ERROR,
                    "读取上传文件失败"
            );
        }
    }

    /**
     * 将摘要字节转成小写十六进制字符串。
     *
     * @param bytes 摘要字节
     * @return 十六进制字符串
     */
    private String toHex(byte[] bytes) {
        // 用普通循环逐字节拼接，避免使用 Stream。
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            int unsigned = value & 0xFF;
            builder.append(HEX_CHARS[unsigned >>> 4]);
            builder.append(HEX_CHARS[unsigned & 0x0F]);
        }
        return builder.toString();
    }

    /**
     * 按内容摘要生成存储路径。
     *
     * <p>路径只包含摘要前两位目录与完整摘要，不含上传日期：同一内容在不同日期上传会得到
     * 同一对象键，才能真正命中秒传与元数据复用；日期分层会让跨天重复上传产生多份物理副本。</p>
     *
     * @param sha256  内容摘要
     * @param fileExt 扩展名
     * @return 形如 {@code {摘要前2位}/{摘要}.{扩展名}} 的相对路径
     */
    private String buildObjectKey(String sha256, String fileExt) {
        // 取摘要前两位作为一级目录，避免单目录文件过多。
        String prefix = sha256.substring(0, 2);

        // 拼出最终相对路径，路径片段全部来自服务端生成。
        return prefix + "/" + sha256 + "." + fileExt;
    }

    /**
     * 生成对外文件键。
     *
     * @return 去掉横线的 UUID 字符串
     */
    private String generateFileKey() {
        // 生成 UUID 并去掉横线，保证长度固定且不可枚举。
        return UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * 解析原始文件名，缺失时使用占位名，超长时按码点截断。
     *
     * <p>原始文件名仅作展示，不参与落盘路径，因而无需清洗路径片段；但它会写入
     * {@code VARCHAR(255)} 列，超长会让落库直接失败并表现为「系统内部异常」。
     * 按码点截断而不是按 char，避免切断代理对留下半个字符。</p>
     *
     * @param file 上传文件
     * @return 原始文件名、占位名或截断后的文件名
     */
    private String resolveOriginalName(MultipartFile file) {
        // 取上传时携带的原始文件名。
        String originalName = file.getOriginalFilename();

        // 文件名缺失时用占位名保证非空。
        if (originalName == null || originalName.isBlank()) {
            return "unnamed";
        }

        // 未超长时原样返回，避免无意义地重建字符串。
        if (originalName.codePointCount(0, originalName.length()) <= MAX_ORIGINAL_NAME_LENGTH) {
            return originalName;
        }

        // 按码点定位截断位置，保证不产生半个代理对。
        int end = originalName.offsetByCodePoints(0, MAX_ORIGINAL_NAME_LENGTH);
        return originalName.substring(0, end);
    }

    /**
     * 查询未删除的文件记录，不存在时返回统一 404 业务异常。
     *
     * @param fileKey 对外文件键
     * @return 文件元数据
     */
    private FileObjectDO requireActiveFile(String fileKey) {
        // 文件键不能为空。
        if (fileKey == null || fileKey.isBlank()) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "文件键不能为空"
            );
        }

        // 按文件键查询未删除的记录。
        FileObjectDO fileObject = fileObjectMapper.selectOne(
                new QueryWrapper<FileObjectDO>()
                        .eq("file_key", fileKey)
                        .eq("is_deleted", NOT_DELETED)
        );

        // 记录不存在或已删除时统一返回 404 语义，不区分存在性。
        if (fileObject == null) {
            throw new BusinessException(
                    CommonErrorCode.NOT_FOUND,
                    "文件不存在"
            );
        }
        return fileObject;
    }

    /**
     * 将文件元数据转换为上传结果视图。
     *
     * @param fileObject 文件元数据
     * @return 上传结果视图
     */
    private FileUploadVO toUploadVO(FileObjectDO fileObject) {
        // 拼接网关下的文件内容访问地址。
        String url = publicBaseUrl + "/files/" + fileObject.getFileKey() + "/content";

        return new FileUploadVO(
                fileObject.getFileKey(),
                url,
                fileObject.getOriginalName(),
                fileObject.getFileExt(),
                fileObject.getContentType(),
                fileObject.getFileSize()
        );
    }

    /**
     * 将文件元数据转换为元数据视图。
     *
     * @param fileObject 文件元数据
     * @return 元数据视图
     */
    private FileMetaVO toMetaVO(FileObjectDO fileObject) {
        return new FileMetaVO(
                fileObject.getFileKey(),
                fileObject.getBizType(),
                fileObject.getBizRef(),
                fileObject.getOriginalName(),
                fileObject.getFileExt(),
                fileObject.getContentType(),
                fileObject.getFileSize(),
                fileObject.getSha256(),
                fileObject.getUploaderId(),
                fileObject.getCreatedAt()
        );
    }
}
