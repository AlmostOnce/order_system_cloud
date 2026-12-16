package com.hbue.ordering.file.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.file.mapper.FileBlacklistMapper;
import com.hbue.ordering.file.mapper.FileObjectMapper;
import com.hbue.ordering.file.model.FileBlacklistDO;
import com.hbue.ordering.file.model.FileObjectDO;
import com.hbue.ordering.file.storage.DetectedFormat;
import com.hbue.ordering.file.storage.FileStorage;
import com.hbue.ordering.file.storage.FileTypeValidator;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 内容黑名单业务测试（台账 B4）。
 *
 * <p>锁定四条边界：被封内容换文件键、换业务位上传都被拦截；封禁按对象键（内容）
 * 落表并快照证据；封禁后只逻辑删除来源文件键，物理文件保留供预览与解封恢复；
 * 未命中黑名单的上传不受影响。</p>
 *
 * @author order-system
 * @date 2026-12-02
 */
class FileBlacklistServiceTest {

    /**
     * 未命中黑名单的空替身：selectCount 返回 null 视为未封禁。
     */
    private FileBlacklistMapper cleanBlacklist() {
        return mock(FileBlacklistMapper.class);
    }

    /**
     * 已封禁黑名单替身：任何对象键查询都返回命中。
     */
    private FileBlacklistMapper bannedBlacklist() {
        FileBlacklistMapper blacklist = mock(FileBlacklistMapper.class);
        when(blacklist.selectCount(any())).thenReturn(1L);
        return blacklist;
    }

    /**
     * 黑名单命中时上传直接拒绝：不写盘、不落元数据。
     * 拦截点在秒传判断之前——被封内容连查库跳过写盘的机会都不该有。
     */
    @Test
    void shouldRejectUploadOfBannedContent() throws Exception {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileStorage storage = mock(FileStorage.class);
        FileStorageServiceImpl service = new FileStorageServiceImpl(
                mapper, bannedBlacklist(), storage, validator("png"),
                new FileStorageServiceImplTest().properties(), mock(com.hbue.ordering.file.service.FileUploadQuota.class), "http://localhost:8080");
        byte[] content = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3};
        MultipartFile file = file(content, "avatar.png");

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.upload(file, "USER_AVATAR", null, 5L, java.util.List.of("CUSTOMER")));

        assertEquals(CommonErrorCode.FORBIDDEN, error.getErrorCode());
        assertTrue(error.getMessage().contains("封禁"), error.getMessage());
        verify(storage, never()).store(anyString(), any(InputStream.class));
        verify(mapper, never()).insert(any(FileObjectDO.class));
    }

    /**
     * 封禁动作：黑名单按对象键落表并快照证据；随后只逻辑删除来源文件键，
     * 不回收物理文件，保证误封后还能预览与解封恢复。
     */
    @Test
    void shouldBanObjectKeyAndKeepEvidenceFile() {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileBlacklistMapper blacklist = cleanBlacklist();
        FileStorage storage = mock(FileStorage.class);
        FileStorageServiceImpl service = new FileStorageServiceImpl(
                mapper, blacklist, storage, validator("png"),
                new FileStorageServiceImplTest().properties(), mock(com.hbue.ordering.file.service.FileUploadQuota.class), "http://localhost:8080");

        FileObjectDO fileObject = new FileObjectDO();
        fileObject.setFileId(9L);
        fileObject.setFileKey("fk-1");
        fileObject.setObjectKey("ab/" + "0".repeat(64) + ".png");
        fileObject.setBizType("USER_AVATAR");
        fileObject.setContentType("image/png");
        fileObject.setOriginalName("avatar.png");
        fileObject.setFileSize(7L);
        fileObject.setUploaderId(5L);
        when(mapper.selectOne(any())).thenReturn(fileObject);
        when(blacklist.selectOne(any())).thenReturn(null);

        service.banContent("fk-1", "违规头像处置", 1L);

        // 黑名单按对象键写入，而不是文件键：换键重传也要被拦。
        ArgumentCaptor<FileBlacklistDO> banned = ArgumentCaptor.forClass(FileBlacklistDO.class);
        verify(blacklist).insert(banned.capture());
        assertEquals(fileObject.getObjectKey(), banned.getValue().getObjectKey());
        assertEquals("fk-1", banned.getValue().getSourceFileKey());
        assertEquals("USER_AVATAR", banned.getValue().getBizType());
        assertEquals(5L, banned.getValue().getUploaderId());
        assertEquals("avatar.png", banned.getValue().getOriginalName());
        assertEquals(FileBlacklistDO.STATUS_ACTIVE, banned.getValue().getStatus());
        assertEquals("违规头像处置", banned.getValue().getReason());
        assertEquals(1L, banned.getValue().getOperatorId());

        // 物理文件必须保留：封禁只做逻辑删除，证据不能被回收。
        verify(storage, never()).delete(anyString());
    }

    /**
     * 重复封禁幂等：对象键已有生效记录时不再插入，也不重复回收物理文件。
     */
    @Test
    void shouldSkipDuplicateBanInsert() {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileBlacklistMapper blacklist = cleanBlacklist();
        FileStorage storage = mock(FileStorage.class);
        FileStorageServiceImpl service = new FileStorageServiceImpl(
                mapper, blacklist, storage, validator("png"),
                new FileStorageServiceImplTest().properties(), mock(com.hbue.ordering.file.service.FileUploadQuota.class), "http://localhost:8080");

        FileObjectDO fileObject = new FileObjectDO();
        fileObject.setFileKey("fk-1");
        fileObject.setObjectKey("ab/" + "0".repeat(64) + ".png");
        fileObject.setContentType("image/png");
        FileBlacklistDO existing = new FileBlacklistDO();
        existing.setId(3L);
        existing.setObjectKey(fileObject.getObjectKey());
        existing.setSourceFileKey("fk-1");
        existing.setStatus(FileBlacklistDO.STATUS_ACTIVE);
        when(mapper.selectOne(any())).thenReturn(fileObject);
        when(blacklist.selectOne(any())).thenReturn(existing);

        Long id = service.banContent("fk-1", "重复处置", 1L, FileBlacklistDO.SOURCE_ADMIN_MANUAL);

        assertEquals(3L, id);
        verify(blacklist, never()).insert(any(FileBlacklistDO.class));
        verify(storage, never()).delete(anyString());
    }

    /**
     * 未命中黑名单的上传不受影响：黑名单查询为空时不拒绝。
     */
    @Test
    void shouldAllowUploadWhenNotBanned() throws Exception {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileStorage storage = mock(FileStorage.class);
        FileStorageServiceImpl service = new FileStorageServiceImpl(
                mapper, cleanBlacklist(), storage, validator("png"),
                new FileStorageServiceImplTest().properties(), mock(com.hbue.ordering.file.service.FileUploadQuota.class), "http://localhost:8080");
        byte[] content = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3};

        service.upload(file(content, "avatar.png"), "USER_AVATAR", null, 5L, java.util.List.of("CUSTOMER"));

        verify(storage).store(anyString(), any(InputStream.class));
        verify(mapper).insert(any(FileObjectDO.class));
    }

    /**
     * 构造文件类型识别器替身。
     */
    private FileTypeValidator validator(String ext) {
        FileTypeValidator validator = mock(FileTypeValidator.class);
        String contentType = "image/" + ext;
        when(validator.detect(any())).thenReturn(new DetectedFormat(ext, contentType));
        return validator;
    }

    /**
     * 构造上传文件替身（带 PNG 魔数头）。
     */
    private MultipartFile file(byte[] content, String filename) throws Exception {
        MultipartFile file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getSize()).thenReturn((long) content.length);
        when(file.getOriginalFilename()).thenReturn(filename);
        when(file.getInputStream()).thenAnswer(inv -> new ByteArrayInputStream(content));
        return file;
    }
}
