package com.hbue.ordering.file.controller;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import com.hbue.ordering.file.config.FileGroupPolicy;
import com.hbue.ordering.file.config.FilePolicyProperties;
import com.hbue.ordering.file.service.FileStorageService;
import com.hbue.ordering.file.vo.FileMetaVO;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 内部元数据接口测试：类型组必须随归属信息一起回传。
 *
 * <p>调用方靠这个字段判断「我接不接受这一类文件」，缺失或错配会让阶段 3 的类型组校验
 * 直接被跳过，因此对字段本身也要断言。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
class FileBindingInternalControllerTest {

    /**
     * 测试用文件键。
     */
    private static final String KEY = "0123456789abcdef0123456789abcdef";

    /**
     * 测试用内部凭据。
     */
    private static final String TOKEN = "internal-test";

    /**
     * 文件存储服务替身。
     */
    private final FileStorageService files = mock(FileStorageService.class);

    /**
     * 被测控制器。
     */
    private final FileBindingInternalController controller =
            new FileBindingInternalController(new InternalScopeTokenVerifier(TOKEN), files, policies());

    /**
     * 图片类业务类型应回传 IMAGE 组。
     */
    @Test
    void shouldExposeImageGroupForImageBizType() {
        when(files.getMeta(KEY)).thenReturn(meta("SUPPORT_IMAGE", "image/png"));

        var response = controller.metadata(TOKEN, KEY);

        assertEquals("IMAGE", response.getData().fileGroup());
        assertEquals("SUPPORT_IMAGE", response.getData().bizType());
        assertEquals(5L, response.getData().uploaderId());
    }

    /**
     * 文档类业务类型应回传 DOCUMENT 组，供调用方拒绝「拿附件当图片」。
     */
    @Test
    void shouldExposeDocumentGroupForTicketAttachment() {
        when(files.getMeta(KEY)).thenReturn(meta("TICKET_ATTACHMENT", "application/pdf"));

        assertEquals("DOCUMENT", controller.metadata(TOKEN, KEY).getData().fileGroup());
    }

    /**
     * 历史数据里的业务类型若未登记，组为空由调用方拒绝，不能猜测。
     */
    @Test
    void shouldReturnNullGroupForUnregisteredBizType() {
        when(files.getMeta(KEY)).thenReturn(meta("LEGACY_UNKNOWN", "image/png"));

        assertNull(controller.metadata(TOKEN, KEY).getData().fileGroup());
    }

    /**
     * 内部凭据不正确时拒绝，避免内网横向调用读取归属信息。
     */
    @Test
    void shouldRejectWrongInternalToken() {
        var exception = assertThrows(BusinessException.class, () -> controller.metadata("wrong", KEY));
        assertEquals(CommonErrorCode.UNAUTHORIZED, exception.getErrorCode());
    }

    /**
     * 封禁端点只对正确内部凭据开放，并透传原因与操作者。
     */
    @Test
    void shouldBanWithValidInternalToken() {
        var response = controller.ban(TOKEN, KEY, new FileBindingInternalController.BanRequest("违规头像处置", 1L));

        assertNull(response.getData());
        org.mockito.Mockito.verify(files).banContent(KEY, "违规头像处置", 1L);
    }

    /**
     * 请求体缺省时按 null 透传，由服务端用统一占位兜底，不因空体 400。
     */
    @Test
    void shouldBanWithoutBody() {
        controller.ban(TOKEN, KEY, null);

        org.mockito.Mockito.verify(files).banContent(KEY, null, null);
    }

    /**
     * 错误内部凭据调用封禁端点同样拒绝。
     */
    @Test
    void shouldRejectBanWithWrongInternalToken() {
        var exception = assertThrows(BusinessException.class,
                () -> controller.ban("wrong", KEY, new FileBindingInternalController.BanRequest("x", 1L)));
        assertEquals(CommonErrorCode.UNAUTHORIZED, exception.getErrorCode());
        org.mockito.Mockito.verify(files, org.mockito.Mockito.never())
                .banContent(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    /**
     * 构造文件元数据。
     *
     * @param bizType     业务类型
     * @param contentType MIME 类型
     * @return 元数据视图
     */
    private FileMetaVO meta(String bizType, String contentType) {
        return new FileMetaVO(KEY, bizType, null, "a.bin", "bin", contentType, 10L, "sha", 5L, null);
    }

    /**
     * 构造与生产配置同构的最小策略。
     *
     * @return 策略配置
     */
    private FilePolicyProperties policies() {
        FileGroupPolicy image = new FileGroupPolicy();
        image.setExtensions(List.of("jpg", "png"));
        image.setMaxSize(DataSize.ofMegabytes(5));
        image.setInline(true);

        FileGroupPolicy document = new FileGroupPolicy();
        document.setExtensions(List.of("pdf"));
        document.setMaxSize(DataSize.ofMegabytes(20));
        document.setInline(false);

        FilePolicyProperties properties = new FilePolicyProperties();
        var groups = new LinkedHashMap<String, FileGroupPolicy>();
        groups.put("IMAGE", image);
        groups.put("DOCUMENT", document);
        properties.setGroups(groups);

        var bizTypes = new LinkedHashMap<String, String>();
        bizTypes.put("SUPPORT_IMAGE", "IMAGE");
        bizTypes.put("USER_AVATAR", "IMAGE");
        bizTypes.put("TICKET_ATTACHMENT", "DOCUMENT");
        properties.setBizTypes(bizTypes);

        var roles = new LinkedHashMap<String, List<String>>();
        roles.put("DOCUMENT", List.of("CUSTOMER"));
        properties.setUploadRoles(roles);
        return properties;
    }
}
