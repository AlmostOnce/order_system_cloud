package com.hbue.ordering.file.service.impl;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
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
 * 落表且重复封禁幂等；封禁后当前文件键被逻辑删除并按引用回收物理文件；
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
                new FileStorageServiceImplTest().properties(), "http://localhost:8080");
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
     * 封禁动作：黑名单按对象键落表，记录原因与操作者；随后逻辑删除当前文件键，
     * 无其他引用时回收物理文件。
     */
    @Test
    void shouldBanObjectKeyAndDeleteFile() {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileBlacklistMapper blacklist = cleanBlacklist();
        FileStorage storage = mock(FileStorage.class);
        FileStorageServiceImpl service = new FileStorageServiceImpl(
                mapper, blacklist, storage, validator("png"),
                new FileStorageServiceImplTest().properties(), "http://localhost:8080");

        FileObjectDO fileObject = new FileObjectDO();
        fileObject.setFileKey("fk-1");
        fileObject.setObjectKey("ab/" + "0".repeat(64) + ".png");
        when(mapper.selectOne(any())).thenReturn(fileObject);
        when(blacklist.selectCount(any())).thenReturn(0L);
        // 逻辑删除后回查引用数：没有其他未删除引用。
        when(mapper.selectCount(any(Wrapper.class))).thenReturn(0L);

        service.banContent("fk-1", "违规头像处置", 1L);

        // 黑名单按对象键写入，而不是文件键：换键重传也要被拦。
        ArgumentCaptor<FileBlacklistDO> banned = ArgumentCaptor.forClass(FileBlacklistDO.class);
        verify(blacklist).insert(banned.capture());
        assertEquals(fileObject.getObjectKey(), banned.getValue().getObjectKey());
        assertEquals("违规头像处置", banned.getValue().getReason());
        assertEquals(1L, banned.getValue().getOperatorId());

        // 物理文件按对象键回收，直链随之失效。
        verify(storage).delete(fileObject.getObjectKey());
    }

    /**
     * 重复封禁幂等：对象键已在黑名单时不再插入，但仍走删除路径清理文件键。
     */
    @Test
    void shouldSkipDuplicateBanInsert() {
        FileObjectMapper mapper = mock(FileObjectMapper.class);
        FileBlacklistMapper blacklist = cleanBlacklist();
        FileStorage storage = mock(FileStorage.class);
        FileStorageServiceImpl service = new FileStorageServiceImpl(
                mapper, blacklist, storage, validator("png"),
                new FileStorageServiceImplTest().properties(), "http://localhost:8080");

        FileObjectDO fileObject = new FileObjectDO();
        fileObject.setFileKey("fk-1");
        fileObject.setObjectKey("ab/" + "0".repeat(64) + ".png");
        when(mapper.selectOne(any())).thenReturn(fileObject);
        when(blacklist.selectCount(any())).thenReturn(1L);
        when(mapper.selectCount(any(Wrapper.class))).thenReturn(0L);

        service.banContent("fk-1", "重复处置", 1L);

        verify(blacklist, never()).insert(any(FileBlacklistDO.class));
        verify(storage).delete(fileObject.getObjectKey());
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
                new FileStorageServiceImplTest().properties(), "http://localhost:8080");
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
