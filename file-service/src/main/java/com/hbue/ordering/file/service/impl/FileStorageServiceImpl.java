package com.hbue.ordering.file.service.impl;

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
import com.hbue.ordering.file.storage.DetectedFormat;
import com.hbue.ordering.file.storage.FileStorage;
import com.hbue.ordering.file.storage.FileTypeValidator;
import com.hbue.ordering.file.vo.FileMetaVO;
import com.hbue.ordering.file.vo.FileUploadVO;
import org.springframework.beans.factory.annotation.Value;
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
 * @author order-system
 * @date 2026-10-16
 */
@Service
public class FileStorageServiceImpl implements FileStorageService {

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
     * 摘要计算的读缓冲大小。
     */
    private static final int DIGEST_BUFFER_BYTES = 8192;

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
     * 创建文件存储服务。
     *
     * @param fileObjectMapper     文件元数据 Mapper
     * @param fileBlacklistMapper  文件内容黑名单 Mapper
     * @param fileStorage          文件存储介质
     * @param fileTypeValidator    文件类型校验器
     * @param filePolicyProperties 文件类型策略配置
     * @param publicBaseUrl        文件访问地址公共前缀
     */
    public FileStorageServiceImpl(
            FileObjectMapper fileObjectMapper,
            FileBlacklistMapper fileBlacklistMapper,
            FileStorage fileStorage,
            FileTypeValidator fileTypeValidator,
            FilePolicyProperties filePolicyProperties,
            @Value("${file.public-base-url}") String publicBaseUrl
    ) {
        this.fileObjectMapper = fileObjectMapper;
        this.fileBlacklistMapper = fileBlacklistMapper;
        this.fileStorage = fileStorage;
        this.fileTypeValidator = fileTypeValidator;
        this.filePolicyProperties = filePolicyProperties;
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

        // 只读文件头做识别：现有格式的特征都在前 12 字节内，无需整份内容。
        DetectedFormat format = fileTypeValidator.detect(readHeader(file));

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
     * 黑名单，此后无论用什么文件键、上传到哪个业务位，同一内容都会被上传拦截拒绝。
     * 封禁后再逻辑删除当前文件键并按引用情况回收物理文件，直链访问立即 404。</p>
     *
     * <p>重复封禁幂等：黑名单表按 object_key 唯一索引，已存在时跳过插入，只走删除路径。
     * 连带语义（处置方案已确认接受）：其他用户上传过的相同内容会被一并封禁，
     * 违规内容按「这份内容不允许进入平台」处置，不按上传者区分。</p>
     */
    @Override
    @Transactional
    public void banContent(String fileKey, String reason, Long operatorId) {
        // 查询未删除的文件记录，不存在按 404 语义处理：重复处置同一文件键会走到这里。
        FileObjectDO fileObject = requireActiveFile(fileKey);

        // 查重后插入黑名单：唯一索引兜底并发，应用层先查避免每次封禁都撞索引异常。
        Long banned = fileBlacklistMapper.selectCount(
                new QueryWrapper<FileBlacklistDO>().eq("object_key", fileObject.getObjectKey())
        );
        if (banned == null || banned == 0L) {
            // 组装黑名单记录；原因为空时用统一占位，保证审计字段非空可读。
            FileBlacklistDO blacklist = new FileBlacklistDO();
            blacklist.setObjectKey(fileObject.getObjectKey());
            blacklist.setReason(reason == null || reason.isBlank() ? "违规内容处置" : reason.trim());
            blacklist.setOperatorId(operatorId);
            fileBlacklistMapper.insert(blacklist);
        }

        // 逻辑删除当前文件键并按引用情况回收物理文件；黑名单已挡住内容复活路径。
        logicalDeleteAndRecycle(fileObject, fileKey);
    }

    /**
     * 逻辑删除文件记录并按引用情况回收物理文件。
     *
     * <p>从 {@link #delete(String, Long, boolean)} 与 {@link #banContent(String, String, Long)}
     * 中提取的公共尾部：先置 {@code is_deleted} 让元数据立即不可见，再回查同一对象键的
     * 未删除引用数，引用数为零时才删除物理文件。物理回收失败只记日志不回滚——
     * 逻辑删除已生效，残留文件可按日志与对象键人工清理。</p>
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
        // 按对象键精确查询黑名单；表很小且 object_key 有唯一索引，点查代价可忽略。
        Long banned = fileBlacklistMapper.selectCount(
                new QueryWrapper<FileBlacklistDO>().eq("object_key", objectKey)
        );

        // 命中即拒绝：403 语义，文案明确指向内容本身而非单次上传。
        if (banned != null && banned > 0L) {
            throw new BusinessException(
                    CommonErrorCode.FORBIDDEN,
                    "该文件内容已被平台封禁，无法上传"
            );
        }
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
     * <p>留空按 {@link FilePolicyProperties#DEFAULT_BIZ_TYPE} 处理以兼容不传 bizType 的旧客户端
     * （该缺省值在启动校验中保证已登记）；非空但未登记的类型直接拒绝。
     * 原实现对未知值照单全收，等于「随便传个字符串就能换一组规则」，这里必须收紧。</p>
     *
     * @param bizType 请求中的业务类型
     * @return 已登记的最终业务类型
     * @throws BusinessException 业务类型未登记时抛出
     */
    private String requireRegisteredBizType(String bizType) {
        // 未传业务类型时使用缺省值。
        if (bizType == null || bizType.isBlank()) {
            return FilePolicyProperties.DEFAULT_BIZ_TYPE;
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
