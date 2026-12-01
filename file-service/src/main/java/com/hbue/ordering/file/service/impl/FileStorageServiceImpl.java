package com.hbue.ordering.file.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.file.config.FileGroupPolicy;
import com.hbue.ordering.file.config.FilePolicyProperties;
import com.hbue.ordering.file.mapper.FileObjectMapper;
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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.UUID;

/**
 * 文件存储业务实现。
 *
 * <p>上传流程为：校验非空 → 按业务类型查类型组 → 校验上传角色 → 校验组内大小
 * → 魔数识别真实格式并与组内允许格式比对 → 计算内容摘要 → 按摘要生成存储路径
 * 并秒传判断 → 生成对外文件键 → 落库元数据。存储路径只由内容摘要决定（不含上传日期），
 * 因此同一内容无论何时上传都落到同一对象键，跨天也不会重复存盘。</p>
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
     * 业务类型缺省值。
     */
    private static final String DEFAULT_BIZ_TYPE = "OTHER";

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
     * @param fileStorage          文件存储介质
     * @param fileTypeValidator    文件类型校验器
     * @param filePolicyProperties 文件类型策略配置
     * @param publicBaseUrl        文件访问地址公共前缀
     */
    public FileStorageServiceImpl(
            FileObjectMapper fileObjectMapper,
            FileStorage fileStorage,
            FileTypeValidator fileTypeValidator,
            FilePolicyProperties filePolicyProperties,
            @Value("${file.public-base-url}") String publicBaseUrl
    ) {
        this.fileObjectMapper = fileObjectMapper;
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

        // 大小上限由类型组决定。
        requireSizeWithin(file, policy);

        // 读取文件字节内容，读取失败按系统异常处理。
        byte[] content = readBytes(file);

        // 先识别真实格式，再与类型组允许列表比对；识别不等于授权。
        DetectedFormat format = fileTypeValidator.detect(content);
        requireAllowedFormat(format, policy);

        // 识别结果已带 MIME，无需再按扩展名二次推断。
        String fileExt = format.ext();
        String contentType = format.contentType();

        // 计算内容摘要，作为存储路径与去重依据。
        String sha256 = computeSha256(content);

        // 按摘要拼出存储路径，路径只含服务端生成的摘要，不含用户输入与上传日期。
        String objectKey = buildObjectKey(sha256, fileExt);

        // 同一内容已存在时跳过写盘（秒传），否则写入存储介质。
        if (!fileStorage.exists(objectKey)) {
            fileStorage.store(objectKey, content);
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
        fileObject.setFileSize((long) content.length);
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

        // 从存储介质读取文件字节内容。
        byte[] content = fileStorage.load(fileObject.getObjectKey());

        // 是否内联由业务类型所属类型组决定：图片内联，文档强制下载。
        FileGroupPolicy policy = filePolicyProperties.policyOf(fileObject.getBizType());

        // 历史数据的业务类型都在映射内；查不到时按下载处理——宁可让图片变成下载，
        // 也不能让文档在浏览器里内联执行。
        boolean inline = policy != null && policy.isInline();

        // 组装内容载体，供内容接口设置响应头并写出字节流。
        return new FileContent(
                content,
                fileObject.getContentType(),
                fileObject.getOriginalName(),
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
     * <p>留空按 OTHER 处理以兼容不传 bizType 的旧客户端；非空但未登记的类型直接拒绝。
     * 原实现对未知值照单全收，等于「随便传个字符串就能换一组规则」，这里必须收紧。</p>
     *
     * @param bizType 请求中的业务类型
     * @return 已登记的最终业务类型
     * @throws BusinessException 业务类型未登记时抛出
     */
    private String requireRegisteredBizType(String bizType) {
        // 未传业务类型时使用缺省值。
        if (bizType == null || bizType.isBlank()) {
            return DEFAULT_BIZ_TYPE;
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
     * 读取上传文件的字节内容。
     *
     * @param file 上传文件
     * @return 文件字节内容
     * @throws BusinessException 读取失败时抛出
     */
    private byte[] readBytes(MultipartFile file) {
        try {
            // 读取全部字节，供类型校验与摘要计算使用。
            return file.getBytes();
        } catch (IOException exception) {
            throw new BusinessException(
                    CommonErrorCode.INTERNAL_ERROR,
                    "读取上传文件失败"
            );
        }
    }

    /**
     * 计算字节内容的 SHA-256 摘要。
     *
     * @param content 文件字节内容
     * @return 64 位小写十六进制摘要
     */
    private String computeSha256(byte[] content) {
        try {
            // 使用 SHA-256 计算内容摘要。
            MessageDigest digest = MessageDigest.getInstance(DIGEST_ALGORITHM);
            byte[] hash = digest.digest(content);

            // 用普通循环逐字节拼接十六进制字符串，避免使用 Stream。
            StringBuilder builder = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                int unsigned = value & 0xFF;
                builder.append(HEX_CHARS[unsigned >>> 4]);
                builder.append(HEX_CHARS[unsigned & 0x0F]);
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new BusinessException(
                    CommonErrorCode.INTERNAL_ERROR,
                    "内容摘要计算失败"
            );
        }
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
     * 解析原始文件名，缺失时使用占位名。
     *
     * <p>原始文件名仅作展示，不参与落盘路径，因而无需清洗路径片段。</p>
     *
     * @param file 上传文件
     * @return 原始文件名或占位名
     */
    private String resolveOriginalName(MultipartFile file) {
        // 取上传时携带的原始文件名。
        String originalName = file.getOriginalFilename();

        // 文件名缺失时用占位名保证非空。
        if (originalName == null || originalName.isBlank()) {
            return "unnamed";
        }
        return originalName;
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
