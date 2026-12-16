package com.hbue.ordering.file.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.file.config.FileGroupPolicy;
import com.hbue.ordering.file.config.FilePolicyProperties;
import com.hbue.ordering.file.mapper.FileObjectMapper;
import com.hbue.ordering.file.model.FileContent;
import com.hbue.ordering.file.model.FileObjectDO;
import com.hbue.ordering.file.service.FileUploadQuota;
import com.hbue.ordering.file.storage.DetectedFormat;
import com.hbue.ordering.file.storage.FileStorage;
import com.hbue.ordering.file.storage.FileTypeValidator;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.util.unit.DataSize;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 文件存储服务测试。
 *
 * <p>覆盖四组行为：对象键按内容寻址且跨天不重复写盘；删除后按引用情况回收物理文件；
 * 类型组策略——未登记业务类型拒绝、跨组格式拒绝、按组大小上限、文档组角色限制、
 * 下载方式由组决定；上传全程流式读写，不把整份内容读成字节数组。</p>
 *
 * @author order-system
 * @date 2026-11-27
 */
class FileStorageServiceImplTest {

    /**
     * 测试用未删除标记。
     */
    private static final int NOT_DELETED = 0;

    /**
     * 原始文件名列宽，与 {@code file_objects.original_name VARCHAR(255)} 一致。
     */
    private static final int ORIGINAL_NAME_MAX_LENGTH = 255;

    /**
     * 图片组允许上传的角色：图片组不限角色，这里给一个普通顾客角色。
     */
    private static final List<String> CUSTOMER = List.of("CUSTOMER");

    /**
     * 上传两次相同内容应得到同一对象键，且第二次命中秒传不再写盘。
     */
    @Test
    void uploadUsesContentAddressedKeyWithoutDateLayer() throws Exception {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileStorage storage = mock(FileStorage.class);
        FileStorageServiceImpl service = service(mapper, storage, validator("png"));
        byte[] content = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3};
        MultipartFile file = file(content, "avatar.png");

        service.upload(file, "USER_AVATAR", 1L, 5L, CUSTOMER);

        ArgumentCaptor<FileObjectDO> first = ArgumentCaptor.forClass(FileObjectDO.class);
        verify(mapper).insert(first.capture());
        String objectKey = first.getValue().getObjectKey();
        // 路径只由摘要构成：不再带 yyyy/MM/dd 前缀，跨天上传同一内容会命中同一对象。
        assertTrue(objectKey.matches("[0-9a-f]{2}/[0-9a-f]{64}\\.png"), objectKey);
        // 写盘走流式重载，不再整块传字节数组。
        verify(storage).store(eq(objectKey), any(InputStream.class));

        // 同一内容再次上传：文件已存在，不再写盘，对象键保持一致（真正去重）。
        when(storage.exists(objectKey)).thenReturn(true);
        service.upload(file, "USER_AVATAR", 1L, 6L, CUSTOMER);

        ArgumentCaptor<FileObjectDO> second = ArgumentCaptor.forClass(FileObjectDO.class);
        verify(mapper, times(2)).insert(second.capture());
        assertEquals(objectKey, second.getAllValues().get(1).getObjectKey());
        verify(storage, times(1)).store(anyString(), any(InputStream.class));
    }

    /**
     * 上传不得把整份文件读进内存：识别只读文件头，摘要与写盘各自流式读取。
     */
    @Test
    void uploadNeverReadsWholeFileIntoMemory() throws Exception {
        FileStorageServiceImpl service = service(mock(FileObjectMapper.class),
                mock(FileStorage.class), validator("png"));
        MultipartFile file = file(new byte[]{(byte) 0x89, 'P', 'N', 'G'}, "avatar.png");

        service.upload(file, "USER_AVATAR", null, 5L, CUSTOMER);

        // getBytes() 会一次性分配整份内容，20MB 并发上传时是堆压力的来源。
        verify(file, never()).getBytes();
    }

    /**
     * 业务类型留空必须拒绝：旧实现回落到 OTHER（IMAGE 组），
     * 等于任何登录用户不传 bizType 就能上传匿名可读的图片。
     */
    @Test
    void shouldRejectBlankBizType() throws Exception {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileStorage storage = mock(FileStorage.class);
        FileStorageServiceImpl service = service(mapper, storage, validator("png"));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.upload(file(new byte[]{1, 2, 3}, "photo.png"), "  ", null, 5L, CUSTOMER));

        assertEquals(CommonErrorCode.BAD_REQUEST, error.getErrorCode());
        assertEquals("请指定上传业务类型", error.getMessage());
        verifyNoInteractions(mapper);
        verifyNoInteractions(storage);
    }

    /**
     * 未登记的业务类型必须拒绝，不能靠客户端随手填一个字符串换一套规则。
     */
    @Test
    void shouldRejectUnregisteredBizType() throws Exception {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileStorage storage = mock(FileStorage.class);
        FileStorageServiceImpl service = service(mapper, storage, validator("png"));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.upload(file(new byte[]{1, 2, 3}, "photo.png"), "FOO", null, 5L, CUSTOMER));

        assertEquals(CommonErrorCode.BAD_REQUEST, error.getErrorCode());
        assertEquals("不支持的业务类型", error.getMessage());
        verifyNoInteractions(storage);
        verify(mapper, never()).insert(any(FileObjectDO.class));
    }

    /**
     * PDF 传到头像类型必须被拒：识别得出 pdf 不代表该业务类型允许 pdf。
     */
    @Test
    void shouldRejectPdfUnderImageBizType() throws Exception {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileStorage storage = mock(FileStorage.class);
        FileStorageServiceImpl service = service(mapper, storage, validator("pdf"));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.upload(pdf(), "USER_AVATAR", null, 5L, CUSTOMER));

        assertEquals(CommonErrorCode.BAD_REQUEST, error.getErrorCode());
        assertTrue(error.getMessage().contains("仅支持图片"), error.getMessage());
        assertTrue(error.getMessage().contains("jpg"), error.getMessage());
        verifyNoInteractions(storage);
        verify(mapper, never()).insert(any(FileObjectDO.class));
    }

    /**
     * 同一个 PDF 换成工单附件类型即可上传，且落库的扩展名与 MIME 正确。
     */
    @Test
    void shouldAcceptPdfUnderDocumentBizType() throws Exception {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileStorageServiceImpl service = service(mapper, mock(FileStorage.class), validator("pdf"));

        service.upload(pdf(), "TICKET_ATTACHMENT", 88L, 5L, CUSTOMER);

        ArgumentCaptor<FileObjectDO> captor = ArgumentCaptor.forClass(FileObjectDO.class);
        verify(mapper).insert(captor.capture());
        FileObjectDO saved = captor.getValue();
        assertEquals("TICKET_ATTACHMENT", saved.getBizType());
        assertEquals("pdf", saved.getFileExt());
        assertEquals("application/pdf", saved.getContentType());
        assertEquals(88L, saved.getBizRef());
    }

    /**
     * 文档组配置了上传角色后，不在列表内的角色必须被拒。
     */
    @Test
    void shouldRejectDocumentUploadForDisallowedRole() throws Exception {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileStorage storage = mock(FileStorage.class);
        FileStorageServiceImpl service = service(mapper, storage, validator("pdf"));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.upload(pdf(), "TICKET_ATTACHMENT", null, 5L, List.of("GUEST")));

        assertEquals(CommonErrorCode.FORBIDDEN, error.getErrorCode());
        verifyNoInteractions(storage);
        verify(mapper, never()).insert(any(FileObjectDO.class));
    }

    /**
     * 图片超过 5MB 被拒，提示带上该组上限；且大小校验在读内容之前，不打开读取流。
     */
    @Test
    void shouldRejectImageLargerThanGroupLimit() throws Exception {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileStorageServiceImpl service = service(mapper, mock(FileStorage.class), validator("png"));
        MultipartFile oversized = file(new byte[]{1, 2, 3}, "big.png", DataSize.ofMegabytes(6).toBytes());

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.upload(oversized, "USER_AVATAR", null, 5L, CUSTOMER));

        assertEquals(CommonErrorCode.BAD_REQUEST, error.getErrorCode());
        assertTrue(error.getMessage().contains("5MB"), error.getMessage());
        verify(oversized, never()).getInputStream();
        verify(mapper, never()).insert(any(FileObjectDO.class));
    }

    /**
     * 20MB 的 PDF 对文档组是允许的：容器上限必须按最大组设置，否则会被提前拒绝。
     */
    @Test
    void shouldAcceptPdfUpToDocumentLimit() throws Exception {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileStorageServiceImpl service = service(mapper, mock(FileStorage.class), validator("pdf"));
        MultipartFile large = file(pdfBytes(), "report.pdf", DataSize.ofMegabytes(20).toBytes());

        service.upload(large, "TICKET_ATTACHMENT", null, 5L, CUSTOMER);

        ArgumentCaptor<FileObjectDO> captor = ArgumentCaptor.forClass(FileObjectDO.class);
        verify(mapper).insert(captor.capture());
        assertEquals("pdf", captor.getValue().getFileExt());
    }

    /**
     * 文档超过 20MB 被拒，提示该组上限而非图片的 5MB。
     */
    @Test
    void shouldRejectDocumentLargerThanGroupLimit() throws Exception {
        FileStorageServiceImpl service = service(mock(FileObjectMapper.class),
                mock(FileStorage.class), validator("pdf"));
        MultipartFile oversized = file(pdfBytes(), "report.pdf", DataSize.ofMegabytes(21).toBytes());

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.upload(oversized, "TICKET_ATTACHMENT", null, 5L, CUSTOMER));

        assertTrue(error.getMessage().contains("20MB"), error.getMessage());
    }

    /**
     * 超长文件名按码点截断到列宽，避免落库时抛完整性异常变成「系统内部异常」。
     */
    @Test
    void shouldTruncateOverlongOriginalName() throws Exception {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileStorageServiceImpl service = service(mapper, mock(FileStorage.class), validator("png"));
        String overlong = "长".repeat(ORIGINAL_NAME_MAX_LENGTH + 50) + ".png";

        service.upload(file(new byte[]{1, 2, 3}, overlong), "USER_AVATAR", null, 5L, CUSTOMER);

        ArgumentCaptor<FileObjectDO> captor = ArgumentCaptor.forClass(FileObjectDO.class);
        verify(mapper).insert(captor.capture());
        String saved = captor.getValue().getOriginalName();
        assertEquals(ORIGINAL_NAME_MAX_LENGTH, saved.codePointCount(0, saved.length()));
    }

    /**
     * 图片内容按 inline 返回，供 {@code <img>} 直接引用。
     */
    @Test
    void loadContentInlinesImages() {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileStorage storage = mock(FileStorage.class);

        FileContent content = load(mapper, storage, "USER_AVATAR", "image/png");

        assertTrue(content.isInline());
        assertEquals("image/png", content.getContentType());
    }

    /**
     * 文档内容按附件下载：PDF 内联打开等于把浏览器执行环境交给上传者。
     */
    @Test
    void loadContentAttachesDocuments() {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileStorage storage = mock(FileStorage.class);

        FileContent content = load(mapper, storage, "TICKET_ATTACHMENT", "application/pdf");

        assertFalse(content.isInline());
        assertEquals("application/pdf", content.getContentType());
    }

    /**
     * 内容以流交付并带回元数据里的字节数，供控制器设置 Content-Length。
     */
    @Test
    void loadContentReturnsStreamWithDeclaredLength() throws Exception {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileStorage storage = mock(FileStorage.class);

        FileContent content = load(mapper, storage, "USER_AVATAR", "image/png");

        assertEquals(3L, content.getContentLength());
        try (InputStream inputStream = content.getContentStream()) {
            assertEquals(3, inputStream.readAllBytes().length);
        }
    }

    /**
     * 删除最后一条引用记录时应回收物理文件。
     */
    @Test
    void deleteRemovesPhysicalFileWhenNoActiveReferenceRemains() {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileStorage storage = mock(FileStorage.class);
        FileStorageServiceImpl service = service(mapper, storage, validator("png"));
        when(mapper.selectOne(any())).thenReturn(fileObject(5L));
        when(mapper.selectCount(any())).thenReturn(0L);

        service.delete("fk", 5L, false);

        verify(storage).delete("ab/sample.png");
    }

    /**
     * 仍有其它未删除记录引用同一对象键时必须保留物理文件。
     */
    @Test
    void deleteKeepsPhysicalFileWhenOtherRecordStillReferencesIt() {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileStorage storage = mock(FileStorage.class);
        FileStorageServiceImpl service = service(mapper, storage, validator("png"));
        when(mapper.selectOne(any())).thenReturn(fileObject(5L));
        when(mapper.selectCount(any())).thenReturn(1L);

        service.delete("fk", 5L, false);

        verify(storage, never()).delete(anyString());
    }

    /**
     * 非本人且非管理员不能删除，也不能触发物理回收。
     */
    @Test
    void deleteRejectsNonOwnerWithoutTouchingStorage() {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileStorage storage = mock(FileStorage.class);
        FileStorageServiceImpl service = service(mapper, storage, validator("png"));
        when(mapper.selectOne(any())).thenReturn(fileObject(5L));

        assertThrows(BusinessException.class, () -> service.delete("fk", 9L, false));

        verify(storage, never()).delete(anyString());
        verify(mapper, never()).selectCount(any());
    }

    /**
     * 读取内容并返回载体。
     *
     * @param mapper      元数据 Mapper 替身
     * @param storage     存储介质替身
     * @param bizType     文件业务类型
     * @param contentType MIME 类型
     * @return 内容载体
     */
    private FileContent load(
            FileObjectMapper mapper,
            FileStorage storage,
            String bizType,
            String contentType
    ) {
        FileObjectDO fileObject = fileObject(5L);
        fileObject.setBizType(bizType);
        fileObject.setContentType(contentType);
        when(mapper.selectOne(any())).thenReturn(fileObject);
        // 每次调用都要给一个未消费的新流，避免同一次测试内复用被关闭的流。
        when(storage.loadStream(anyString()))
                .thenAnswer(invocation -> new ByteArrayInputStream(new byte[]{1, 2, 3}));

        return service(mapper, storage, validator("png")).loadContent("fk");
    }

    /**
     * 构造被测服务，类型组策略与 {@code application.yml} 的默认值一致。
     *
     * @param mapper    元数据 Mapper 替身
     * @param storage   存储介质替身
     * @param validator 类型识别器替身
     * @return 被测服务
     */
    private FileStorageServiceImpl service(
            FileObjectMapper mapper,
            FileStorage storage,
            FileTypeValidator validator
    ) {
        return service(mapper, storage, validator, mock(com.hbue.ordering.file.mapper.FileBlacklistMapper.class));
    }

    /**
     * 构造被测服务（可注入黑名单替身）。
     *
     * @param mapper    元数据 Mapper 替身
     * @param storage   存储介质替身
     * @param validator 类型识别器替身
     * @param blacklist 内容黑名单 Mapper 替身
     * @return 被测服务
     */
    private FileStorageServiceImpl service(
            FileObjectMapper mapper,
            FileStorage storage,
            FileTypeValidator validator,
            com.hbue.ordering.file.mapper.FileBlacklistMapper blacklist
    ) {
        // 配额校验用替身：本测试类只验证上传规则本身，配额行为由配额组件单独负责。
        return new FileStorageServiceImpl(
                mapper, blacklist, storage, validator, properties(), mock(FileUploadQuota.class), "http://localhost:8080");
    }

    /**
     * 构造与默认配置等价的类型组策略。
     *
     * @return 类型组策略
     */
    FilePolicyProperties properties() {        FilePolicyProperties properties = new FilePolicyProperties();

        FileGroupPolicy image = new FileGroupPolicy();
        image.setLabel("图片");
        image.setExtensions(List.of("jpg", "jpeg", "png", "gif", "webp"));
        image.setMaxSize(DataSize.ofMegabytes(5));
        image.setInline(true);
        properties.getGroups().put("IMAGE", image);

        FileGroupPolicy document = new FileGroupPolicy();
        document.setLabel("文档");
        document.setExtensions(List.of("pdf"));
        document.setMaxSize(DataSize.ofMegabytes(20));
        document.setInline(false);
        properties.getGroups().put("DOCUMENT", document);

        properties.getBizTypes().put("USER_AVATAR", "IMAGE");
        properties.getBizTypes().put(FilePolicyProperties.DEFAULT_BIZ_TYPE, "IMAGE");
        properties.getBizTypes().put("TICKET_ATTACHMENT", "DOCUMENT");
        properties.getUploadRoles().put("DOCUMENT", List.of("CUSTOMER", "SYSTEM_ADMIN"));
        return properties;
    }

    /**
     * 构造文件类型识别器替身。
     *
     * @param ext 识别出的扩展名
     * @return 校验器替身
     */
    private FileTypeValidator validator(String ext) {
        FileTypeValidator validator = mock(FileTypeValidator.class);
        String contentType = "pdf".equals(ext) ? "application/pdf" : "image/" + ext;
        when(validator.detect(any())).thenReturn(new DetectedFormat(ext, contentType));
        return validator;
    }

    /**
     * 构造上传文件替身。
     *
     * @param content  文件内容
     * @param filename 原始文件名
     * @return 上传文件替身
     * @throws Exception 读取字节时抛出
     */
    private MultipartFile file(byte[] content, String filename) throws Exception {
        return file(content, filename, content.length);
    }

    /**
     * 构造指定声明大小的上传文件替身。
     *
     * @param content  文件内容
     * @param filename 原始文件名
     * @param size     声明的字节数，用于构造超限场景
     * @return 上传文件替身
     * @throws Exception 读取字节时抛出
     */
    private MultipartFile file(byte[] content, String filename, long size) throws Exception {
        MultipartFile file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getSize()).thenReturn(size);
        // 每次打开都返回新的流，模拟容器对临时文件可重复读取。
        when(file.getInputStream()).thenAnswer(invocation -> new ByteArrayInputStream(content));
        when(file.getOriginalFilename()).thenReturn(filename);
        return file;
    }

    /**
     * 构造上传 PDF 的替身。
     *
     * @return 上传文件替身
     * @throws Exception 读取字节时抛出
     */
    private MultipartFile pdf() throws Exception {
        return file(pdfBytes(), "report.pdf");
    }

    /**
     * PDF 文件头字节。
     *
     * @return 以 %PDF- 开头的字节
     */
    private byte[] pdfBytes() {
        return new byte[]{0x25, 0x50, 0x44, 0x46, 0x2D, 0x31, 0x2E, 0x37};
    }

    /**
     * 构造未删除的文件元数据。
     *
     * @param uploaderId 上传人编号
     * @return 文件元数据
     */
    private FileObjectDO fileObject(Long uploaderId) {
        FileObjectDO fileObject = new FileObjectDO();
        fileObject.setFileKey("fk");
        fileObject.setObjectKey("ab/sample.png");
        fileObject.setBizType("USER_AVATAR");
        fileObject.setOriginalName("sample.png");
        fileObject.setContentType("image/png");
        fileObject.setFileSize(3L);
        fileObject.setUploaderId(uploaderId);
        fileObject.setIsDeleted(NOT_DELETED);
        return fileObject;
    }
}
