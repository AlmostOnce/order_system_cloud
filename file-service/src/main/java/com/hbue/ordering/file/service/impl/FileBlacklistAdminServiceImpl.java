package com.hbue.ordering.file.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.file.mapper.FileBlacklistMapper;
import com.hbue.ordering.file.mapper.FileObjectMapper;
import com.hbue.ordering.file.model.FileBlacklistDO;
import com.hbue.ordering.file.model.FileContent;
import com.hbue.ordering.file.model.FileObjectDO;
import com.hbue.ordering.file.service.FileBlacklistAdminService;
import com.hbue.ordering.file.service.FileStorageService;
import com.hbue.ordering.file.storage.FileStorage;
import com.hbue.ordering.file.vo.FileBlacklistItemVO;
import com.hbue.ordering.file.vo.FileBlacklistPageVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 系统管理员图片黑名单管理实现。
 *
 * <p>读取路径只依赖文件库自身的证据快照，不跨库读用户表：上传者与操作者只回传
 * 用户 ID，展示名由管理端调用账号目录批量解析。这样用户服务短暂不可用时，黑名单
 * 仍可浏览与解封，不会因为一个展示字段把处置能力拖死。</p>
 *
 * <p>写路径复用 {@link FileStorageService#banContent(String, String, Long, String)}：
 * 来源校验、幂等、证据快照与逻辑删除都在存储服务内完成，本类只负责把管理端输入
 * （图片地址、文件键或内容摘要）解析成文件键，并在需要时恢复来源引用。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@Service
public class FileBlacklistAdminServiceImpl
        extends ServiceImpl<FileBlacklistMapper, FileBlacklistDO>
        implements FileBlacklistAdminService {

    /**
     * 当前类日志对象。
     */
    private static final Logger log = LoggerFactory.getLogger(FileBlacklistAdminServiceImpl.class);

    /**
     * 默认每页条数。
     */
    private static final int DEFAULT_PAGE_SIZE = 20;

    /**
     * 单页最大条数，避免一次拉取过多记录。
     */
    private static final int MAX_PAGE_SIZE = 50;

    /**
     * 业务类型列宽，与 {@code file_blacklist.biz_type VARCHAR(32)} 对齐。
     */
    private static final int MAX_BIZ_TYPE_LENGTH = 32;

    /**
     * 合法游标格式：正整数，长度不足以溢出 long。
     */
    private static final String CURSOR_PATTERN = "[1-9][0-9]{0,18}";

    /**
     * 状态：生效。
     */
    private static final int STATUS_ACTIVE = FileBlacklistDO.STATUS_ACTIVE;

    /**
     * 状态：已解封。
     */
    private static final int STATUS_REVOKED = FileBlacklistDO.STATUS_REVOKED;

    /**
     * 文件逻辑删除标记。
     */
    private static final int DELETED = 1;

    /**
     * 文件未删除标记。
     */
    private static final int NOT_DELETED = 0;

    /**
     * 图片地址中的文件键：允许带 /content 后缀与查询串、锚点。
     */
    private static final Pattern FILE_URL_PATTERN =
            Pattern.compile("/files/([0-9a-fA-F]{32})(?:/content)?/?(?:[?#].*)?$");

    /**
     * 32 位十六进制文件键。
     */
    private static final Pattern FILE_KEY_PATTERN = Pattern.compile("[0-9a-fA-F]{32}");

    /**
     * 64 位十六进制内容摘要。
     */
    private static final Pattern SHA256_PATTERN = Pattern.compile("[0-9a-fA-F]{64}");

    /**
     * 对象键形态：两位摘要前缀 + 64 位摘要 + 扩展名。
     */
    private static final Pattern OBJECT_KEY_PATTERN =
            Pattern.compile("[0-9a-fA-F]{2}/[0-9a-fA-F]{64}\\.[a-zA-Z0-9]{1,8}");

    /**
     * 黑名单数据访问接口。
     */
    private final FileBlacklistMapper fileBlacklistMapper;

    /**
     * 文件元数据访问接口，用于按摘要或对象键反查来源文件键。
     */
    private final FileObjectMapper fileObjectMapper;

    /**
     * 文件存储介质，用于判断物理文件是否仍在并提供预览流。
     */
    private final FileStorage fileStorage;

    /**
     * 文件存储业务服务，复用其封禁与幂等语义。
     */
    private final FileStorageService fileStorageService;

    /**
     * 创建管理端图片黑名单服务。
     *
     * @param fileBlacklistMapper 黑名单数据访问接口
     * @param fileObjectMapper    文件元数据访问接口
     * @param fileStorage         文件存储介质
     * @param fileStorageService  文件存储业务服务
     */
    public FileBlacklistAdminServiceImpl(
            FileBlacklistMapper fileBlacklistMapper,
            FileObjectMapper fileObjectMapper,
            FileStorage fileStorage,
            FileStorageService fileStorageService
    ) {
        this.fileBlacklistMapper = fileBlacklistMapper;
        this.fileObjectMapper = fileObjectMapper;
        this.fileStorage = fileStorage;
        this.fileStorageService = fileStorageService;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public FileBlacklistPageVO list(String keyword, String bizType, Integer status, String cursor, int size) {
        // 状态只接受生效/已解封两种取值，其它值说明前端或调用方参数错误。
        requireValidStatus(status);
        String normalizedBizType = normalizeBizType(bizType);
        Long cursorId = parseCursor(cursor);
        int limit = normalizePageSize(size);

        // 关键词先转义通配符再拼 LIKE 模式；SQL 侧用 ESCAPE '!' 声明转义符。
        String keywordPattern = likePattern(trimToNull(keyword));

        // 多取一条用于判断是否还有下一页，避免额外 count 查询。
        List<FileBlacklistDO> rows = fileBlacklistMapper.selectAdminPage(
                keywordPattern,
                normalizedBizType,
                status,
                cursorId,
                limit + 1
        );
        if (rows == null || rows.isEmpty()) {
            return new FileBlacklistPageVO(List.of(), null, false);
        }

        boolean hasMore = rows.size() > limit;
        List<FileBlacklistDO> visible = hasMore ? rows.subList(0, limit) : rows;
        List<FileBlacklistItemVO> items = new ArrayList<>(visible.size());
        for (FileBlacklistDO row : visible) {
            items.add(toItem(row));
        }
        String nextCursor = hasMore ? String.valueOf(visible.get(visible.size() - 1).getId()) : null;
        return new FileBlacklistPageVO(items, nextCursor, hasMore);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public FileBlacklistItemVO ban(Long operatorId, String target, String reason) {
        requireOperator(operatorId);

        // 把管理端输入解析成文件键：支持复制图片地址、直接粘贴文件键或内容摘要。
        String fileKey = resolveFileKey(target);

        // 复用存储服务的封禁：来源固定为管理端手动，证据与幂等规则与内部处置一致。
        Long id = fileStorageService.banContent(
                fileKey,
                reason,
                operatorId,
                FileBlacklistDO.SOURCE_ADMIN_MANUAL
        );
        return toItem(requireRecord(id));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void revoke(Long operatorId, Long id) {
        requireOperator(operatorId);
        FileBlacklistDO record = requireRecord(id);

        // 已解封直接返回，重复点击不报错，也不覆盖首次解封人与时间。
        if (Integer.valueOf(STATUS_REVOKED).equals(record.getStatus())) {
            return;
        }

        // 条件更新兜底并发解封：只有仍处于生效状态时才写入解封信息。
        UpdateWrapper<FileBlacklistDO> update = new UpdateWrapper<>();
        update.eq("id", id)
                .eq("status", STATUS_ACTIVE)
                .set("status", STATUS_REVOKED)
                .set("revoked_by", operatorId)
                .set("revoked_at", LocalDateTime.now());
        fileBlacklistMapper.update(null, update);

        // 恢复来源文件键，让原图片重新可访问；其它同内容引用从未被删除。
        restoreSourceReference(record);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public FileContent preview(Long id) {
        FileBlacklistDO record = requireRecord(id);

        // 物理文件缺失时如实报 404，由前端展示「不可预览」，不给必然失败的预览入口。
        if (!safeExists(record.getObjectKey())) {
            throw new BusinessException(
                    CommonErrorCode.NOT_FOUND,
                    "原始文件已不存在，无法预览"
            );
        }

        InputStream stream = fileStorage.loadStream(record.getObjectKey());
        String contentType = record.getContentType() == null || record.getContentType().isBlank()
                ? MediaType.APPLICATION_OCTET_STREAM_VALUE
                : record.getContentType();
        String originalName = record.getOriginalName() == null || record.getOriginalName().isBlank()
                ? "banned-image"
                : record.getOriginalName();
        long fileSize = record.getFileSize() == null ? 0L : record.getFileSize();

        // 预览只用于管理员辨认，始终内联；响应头由控制器统一设置 private, no-store。
        return new FileContent(stream, contentType, originalName, fileSize, true);
    }

    /**
     * 恢复来源文件键的引用。
     *
     * <p>只有同时满足三个条件才恢复：来源键存在、当前是逻辑删除状态、物理文件仍在。
     * 历史黑名单记录的物理文件可能已被旧逻辑回收，此时无法恢复，但解封本身仍然成功，
     * 不做回滚——否则管理员会陷入「解封失败但状态已变」的矛盾。</p>
     *
     * @param record 已解封的黑名单记录
     */
    private void restoreSourceReference(FileBlacklistDO record) {
        String sourceFileKey = trimToNull(record.getSourceFileKey());
        if (sourceFileKey == null || !safeExists(record.getObjectKey())) {
            return;
        }

        FileObjectDO source = selectFileByKeyIncludingDeleted(sourceFileKey);
        if (source == null
                || !Integer.valueOf(DELETED).equals(source.getIsDeleted())
                || !record.getObjectKey().equals(source.getObjectKey())) {
            return;
        }

        UpdateWrapper<FileObjectDO> update = new UpdateWrapper<>();
        update.eq("file_key", sourceFileKey)
                .eq("object_key", record.getObjectKey())
                .eq("is_deleted", DELETED)
                .set("is_deleted", NOT_DELETED);
        fileObjectMapper.update(null, update);
    }

    /**
     * 把管理端输入解析成文件键。
     *
     * @param target 图片地址、32 位文件键、64 位摘要或对象键
     * @return 文件键
     * @throws BusinessException 输入为空或无法匹配任何已知形态时抛出
     */
    private String resolveFileKey(String target) {
        String value = target == null ? "" : target.trim();
        if (value.isEmpty()) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "请输入图片地址或文件键"
            );
        }

        // 完整图片地址：从 /files/{32位键}(/content) 中取键，忽略查询串与锚点。
        Matcher urlMatcher = FILE_URL_PATTERN.matcher(value);
        if (urlMatcher.find()) {
            return urlMatcher.group(1).toLowerCase(Locale.ROOT);
        }

        // 直接粘贴文件键。
        if (FILE_KEY_PATTERN.matcher(value).matches()) {
            return value.toLowerCase(Locale.ROOT);
        }

        // 粘贴内容摘要：反查最近一条文件元数据，拿到可封禁的文件键。
        if (SHA256_PATTERN.matcher(value).matches()) {
            return fileKeyBySha256(value.toLowerCase(Locale.ROOT));
        }

        // 粘贴对象键：与摘要同理，便于运维按日志里的 objectKey 直接拉黑。
        if (OBJECT_KEY_PATTERN.matcher(value).matches()) {
            return fileKeyByObjectKey(value);
        }

        throw new BusinessException(
                CommonErrorCode.BAD_REQUEST,
                "请输入图片地址、32 位文件键或 64 位内容摘要"
        );
    }

    /**
     * 按内容摘要反查最近一条文件记录的文件键。
     *
     * @param sha256 小写内容摘要
     * @return 文件键
     * @throws BusinessException 没有对应文件记录时抛出
     */
    private String fileKeyBySha256(String sha256) {
        FileObjectDO fileObject = fileObjectMapper.selectOne(
                new QueryWrapper<FileObjectDO>()
                        .eq("sha256", sha256)
                        .orderByDesc("file_id")
                        .last("LIMIT 1")
        );
        if (fileObject == null) {
            throw new BusinessException(
                    CommonErrorCode.NOT_FOUND,
                    "未找到该内容对应的文件记录"
            );
        }
        return fileObject.getFileKey();
    }

    /**
     * 按对象键反查最近一条文件记录的文件键。
     *
     * @param objectKey 内容对象键
     * @return 文件键
     * @throws BusinessException 没有对应文件记录时抛出
     */
    private String fileKeyByObjectKey(String objectKey) {
        FileObjectDO fileObject = fileObjectMapper.selectOne(
                new QueryWrapper<FileObjectDO>()
                        .eq("object_key", objectKey)
                        .orderByDesc("file_id")
                        .last("LIMIT 1")
        );
        if (fileObject == null) {
            throw new BusinessException(
                    CommonErrorCode.NOT_FOUND,
                    "未找到该内容对应的文件记录"
            );
        }
        return fileObject.getFileKey();
    }

    /**
     * 按文件键查询文件记录，包含已逻辑删除的行。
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
     * 读取黑名单记录，不存在按 404 语义处理。
     *
     * @param id 记录主键
     * @return 黑名单记录
     */
    private FileBlacklistDO requireRecord(Long id) {
        if (id == null) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "黑名单记录标识不能为空"
            );
        }
        FileBlacklistDO record = fileBlacklistMapper.selectById(id);
        if (record == null) {
            throw new BusinessException(
                    CommonErrorCode.NOT_FOUND,
                    "黑名单记录不存在"
            );
        }
        return record;
    }

    /**
     * 校验操作者身份存在。
     *
     * @param operatorId 操作者用户 ID
     */
    private void requireOperator(Long operatorId) {
        if (operatorId == null) {
            throw new BusinessException(
                    CommonErrorCode.UNAUTHORIZED,
                    "未登录或登录已过期"
            );
        }
    }

    /**
     * 校验状态筛选取值。
     *
     * @param status 状态，可为空
     */
    private void requireValidStatus(Integer status) {
        if (status == null) {
            return;
        }
        if (status != STATUS_ACTIVE && status != STATUS_REVOKED) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "黑名单状态只能是 0（已解封）或 1（生效）"
            );
        }
    }

    /**
     * 规范化业务类型筛选。
     *
     * @param bizType 原始业务类型
     * @return 去空白后的业务类型；空输入返回 null
     */
    private String normalizeBizType(String bizType) {
        String normalized = trimToNull(bizType);
        if (normalized == null) {
            return null;
        }
        if (normalized.length() > MAX_BIZ_TYPE_LENGTH) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "业务类型长度不能超过 " + MAX_BIZ_TYPE_LENGTH
            );
        }
        return normalized;
    }

    /**
     * 解析游标为内部主键。
     *
     * @param cursor 上一页返回的 nextCursor
     * @return 游标主键；首屏为空时返回 null
     */
    private Long parseCursor(String cursor) {
        String normalized = trimToNull(cursor);
        if (normalized == null) {
            return null;
        }
        if (!normalized.matches(CURSOR_PATTERN)) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "黑名单游标无效"
            );
        }
        return Long.valueOf(normalized);
    }

    /**
     * 规范化每页条数。
     *
     * @param size 请求条数
     * @return 落在允许区间内的条数
     */
    private int normalizePageSize(int size) {
        if (size <= 0) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(size, MAX_PAGE_SIZE);
    }

    /**
     * 把关键词转换为 LIKE 匹配串。
     *
     * <p>先转义转义符本身，再转义 {@code %} 与 {@code _}，防止用户输入被当作
     * 通配符扩大检索范围；SQL 中使用 {@code ESCAPE '!'} 声明转义符。</p>
     *
     * @param keyword 已去空格的关键词，可为 null
     * @return 形如 {@code %keyword%} 的匹配串；关键词为空时返回 null
     */
    private String likePattern(String keyword) {
        if (keyword == null) {
            return null;
        }
        String escaped = keyword
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
        return "%" + escaped + "%";
    }

    /**
     * 去掉首尾空白，空串转为 null。
     *
     * @param value 原始字符串
     * @return 去空格后的字符串或 null
     */
    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 判断物理文件是否存在。
     *
     * <p>存储介质的瞬时错误不应该让整页列表失败：列表主要是证据索引，预览可用性
     * 退化显示为 false 仍能完成解封与排障。</p>
     *
     * @param objectKey 内容对象键
     * @return 存在返回 true；缺失或查询异常返回 false
     */
    private boolean safeExists(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return false;
        }
        try {
            return fileStorage.exists(objectKey);
        } catch (RuntimeException exception) {
            log.warn("检查黑名单物理文件失败，按不可预览处理，objectKey={}", objectKey, exception);
            return false;
        }
    }

    /**
     * 将持久化对象转换为管理端视图。
     *
     * @param record 黑名单记录
     * @return 管理端视图
     */
    private FileBlacklistItemVO toItem(FileBlacklistDO record) {
        return new FileBlacklistItemVO(
                record.getId(),
                record.getObjectKey(),
                record.getSourceFileKey(),
                record.getBizType(),
                record.getBizRef(),
                record.getUploaderId(),
                record.getOriginalName(),
                record.getContentType(),
                record.getFileSize(),
                record.getReason(),
                record.getOperatorId(),
                record.getSource(),
                record.getStatus(),
                record.getRevokedBy(),
                record.getRevokedAt(),
                record.getCreatedAt(),
                safeExists(record.getObjectKey())
        );
    }
}
