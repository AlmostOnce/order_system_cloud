package com.hbue.ordering.common.web.media;

import tools.jackson.databind.JsonNode;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 通过文件服务验证文件归属与类型组；不跨库读取文件表，不访问客户端提供的地址。
 *
 * <p>业务单据只保存文件键，因此「这个键能不能挂到当前业务上」必须由文件服务回答。本类负责
 * 把问题问对：除了 {@code uploaderId + bizType + bizRef} 三元组，还要确认文件所属的类型组
 * 是调用方声明接受的那一类。最后一条是阶段 3 的关键——{@link FileGroup#IMAGE} 的业务不能被
 * 塞进来一个 PDF，即使这个 PDF 确实是本人上传的。</p>
 *
 * <p>类型组由文件服务侧配置维护，调用方不复制「允许哪些扩展名、上限多大」这类规则，只声明
 * 语义上的组。避免出现「文件服务放开了 PDF，调用方仍按图片 MIME 拒绝」的两道门不一致。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@Component
public class ManagedFileClient {

    /**
     * 当前类日志对象，用于记录契约不一致等需要排查的事件。
     */
    private static final Logger log = LoggerFactory.getLogger(ManagedFileClient.class);

    /**
     * 文件服务内部元数据接口客户端。
     */
    private final RestClient client;

    /**
     * 文件服务内部内容流客户端。
     *
     * <p>与元数据客户端分开是因为两者的超时口径不同：元数据查询要求快速失败，内容读取要
     * 容纳 20MB 文档的完整传输。共用一个 5 秒读超时的客户端会让大文件读取在正常网络下也失败。</p>
     */
    private final RestClient contentClient;

    /**
     * 服务间内部调用凭据。
     */
    private final String internalToken;

    /**
     * 创建文件客户端。
     *
     * @param fileServiceBaseUrl 文件服务基础地址
     * @param internalToken      内部调用凭据
     * @param contentReadTimeoutMs 内容流读取超时（毫秒）
     */
    public ManagedFileClient(@Value("${file.service-base-url:http://localhost:9102}") String fileServiceBaseUrl,
                             @Value("${internal.scope.token:}") String internalToken,
                             @Value("${file.content-read-timeout-ms:30000}") int contentReadTimeoutMs) {
        this.internalToken = internalToken;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(5000);
        this.client = RestClient.builder().baseUrl(fileServiceBaseUrl).requestFactory(factory).build();

        // 内容读取单独放宽读超时：文档最大 20MB，按 30 秒上限配置，正常网络下远小于该值。
        SimpleClientHttpRequestFactory contentFactory = new SimpleClientHttpRequestFactory();
        contentFactory.setConnectTimeout(3000);
        contentFactory.setReadTimeout(Math.max(1000, contentReadTimeoutMs));
        this.contentClient = RestClient.builder().baseUrl(fileServiceBaseUrl).requestFactory(contentFactory).build();
    }

    /**
     * 更新场景下解析文件键：省略字段保留旧值，空串清除，未改变的引用不重复校验归属。
     *
     * <p>「未改变的引用不重复校验」是必要的：图片由操作者 A 上传、之后由操作者 B 编辑商品但
     * 没有换图时，若每次都要求原上传人权限，B 会莫名其妙地改不动商品。</p>
     *
     * @param requested      请求中的文件键；null 表示不修改
     * @param existing       当前已保存的文件键
     * @param operatorId     操作者用户 ID
     * @param bizType        业务类型
     * @param bizRef         关联业务主键，可为空
     * @param allowedGroups  本次接受的类型组
     * @return 最终应保存的文件键；空串表示清除
     */
    public String resolveUpdateKey(String requested, String existing, Long operatorId, String bizType, Long bizRef,
                                   FileGroup... allowedGroups) {
        // 未提交字段表示不改动现有引用。
        if (requested == null) {
            return existing;
        }

        // 空串表示清除引用；与现有值相同则无需再问文件服务。
        String key = FileReferences.normalize(requested);
        if (key == null || key.equals(existing)) {
            return key;
        }
        return requireFileKey(key, operatorId, bizType, bizRef, allowedGroups);
    }

    /**
     * 文件服务内部返回的原件元数据。
     *
     * <p>业务侧登记文件引用时需要把文件名、扩展名、大小与摘要一起落库，用于展示、
     * 判断是否需要重建以及核对原件是否被替换。这些字段全部由文件服务给出，调用方
     * 不接受客户端自行填写，避免台账信息与真实原件脱节。</p>
     *
     * @param fileKey 文件键
     * @param fileName 原始文件名
     * @param extension 扩展名（小写）
     * @param contentType MIME 类型
     * @param group 类型组名
     * @param size 字节数
     * @param sha256 内容摘要
     */
    public record FileMetadata(String fileKey, String fileName, String extension, String contentType,
                               String group, long size, String sha256) {
    }

    /**
     * 校验文件归属与类型组，并返回原件元数据。
     *
     * <p>与 {@link #requireFileKey} 走同一套归属与类型校验，区别只是把文件服务返回的
     * 元数据一并交给调用方。需要把原件信息写入业务台账（知识文档的文件名、摘要、
     * 大小）时使用本方法，避免先校验再单独查一次元数据。</p>
     *
     * @param fileKey       文件键
     * @param operatorId    操作者用户 ID
     * @param bizType       业务类型，必须与上传时登记的一致
     * @param bizRef        关联业务主键；为空表示该业务类型不绑定具体单据
     * @param allowedGroups 本次接受的类型组，至少一个
     * @return 已校验的原件元数据
     * @throws BusinessException 键格式错误、文件不存在、归属不符或类型组不符时抛出
     */
    public FileMetadata requireMetadata(String fileKey, Long operatorId, String bizType, Long bizRef,
                                        FileGroup... allowedGroups) {
        String key = requireValidatedKey(fileKey, operatorId, bizType, allowedGroups);
        JsonNode data = fetchMetadata(key);
        requireOwnership(data, key, operatorId, bizType, bizRef);
        requireGroup(data, allowedGroups);
        return new FileMetadata(key,
                data.path("originalName").asText(""),
                data.path("fileExt").asText(""),
                data.path("contentType").asText(""),
                data.path("fileGroup").asText(""),
                data.path("fileSize").isIntegralNumber() ? data.path("fileSize").asLong() : 0L,
                data.path("sha256").asText(""));
    }

    /**
     * 校验文件存在、由当前操作者上传、业务归属一致，且属于调用方接受的类型组。
     *
     * @param fileKey       客户端提交的文件键
     * @param operatorId    操作者用户 ID
     * @param bizType       业务类型，必须与上传时登记的一致
     * @param bizRef        关联业务主键；为空表示该业务类型不绑定具体单据
     * @param allowedGroups 本次接受的类型组，至少一个
     * @return 规整后的文件键
     * @throws BusinessException 键格式错误、文件不存在、归属不符或类型组不符时抛出
     */
    public String requireFileKey(String fileKey, Long operatorId, String bizType, Long bizRef,
                                 FileGroup... allowedGroups) {
        return requireMetadata(fileKey, operatorId, bizType, bizRef, allowedGroups).fileKey();
    }

    /**
     * 校验键格式、操作者、业务类型、内部凭据与类型组声明，返回规整后的文件键。
     *
     * @param fileKey       客户端提交的文件键
     * @param operatorId    操作者用户 ID
     * @param bizType       业务类型
     * @param allowedGroups 本次接受的类型组
     * @return 32 位十六进制文件键
     */
    private String requireValidatedKey(String fileKey, Long operatorId, String bizType, FileGroup... allowedGroups) {
        // 键必须是 32 位十六进制，避免把 URL 或路径片段当成键转发给文件服务。
        String key = FileReferences.normalize(fileKey);
        if (key == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "文件键不能为空");
        }

        // 调用方没声明接受什么类型，属于编码错误：放行等于绕过类型校验。
        if (allowedGroups == null || allowedGroups.length == 0) {
            throw new BusinessException(CommonErrorCode.INTERNAL_ERROR, "未声明可接受的文件类型组");
        }

        // 缺少操作者或业务类型时无法判定归属，按服务端错误处理而不是放行。
        if (operatorId == null || bizType == null || bizType.isBlank()) {
            throw new BusinessException(CommonErrorCode.INTERNAL_ERROR, "文件归属校验参数缺失");
        }

        // 没有内部凭据就无法证明调用方身份，宁可失败也不要以匿名身份查询。
        if (internalToken == null || internalToken.isBlank()) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "文件内部调用凭据未配置");
        }
        return key;
    }

    /**
     * 打开文件服务内部内容流。
     *
     * <p>文件服务只对 {@code KNOWLEDGE} 组放行内部读取；调用方拿到流后负责关闭，本方法不缓存、
     * 不落盘，也不把内容读成字节数组。读取超时由 {@code file.content-read-timeout-ms} 单独
     * 控制，避免 20MB 文档被元数据接口的短超时截断。</p>
     *
     * @param fileKey 文件键
     * @return 文件内容流，调用方必须在使用后关闭
     * @throws BusinessException 键格式错误、凭据缺失、文件不允许内部读取或文件服务不可用时抛出
     */
    public InputStream openContent(String fileKey) {
        // 键必须是 32 位十六进制，避免把任意字符串、URL 或路径片段转发给文件服务。
        String key = FileReferences.normalize(fileKey);
        if (key == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "文件键不能为空");
        }

        // 缺少内部凭据时无法证明调用方身份，宁可失败也不要以匿名身份读取内容。
        if (internalToken == null || internalToken.isBlank()) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "文件内部调用凭据未配置");
        }

        try {
            return contentClient.get().uri("/internal/files/{key}/content", key)
                    .header("X-Internal-Token", internalToken)
                    .exchange((request, response) -> {
                        // 403/404 都说明无法证明可读，统一按服务不可用上抛，不把内部状态暴露给调用方。
                        if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE,
                                    "无法读取文件内容，请稍后重试");
                        }
                        return response.getBody();
                    });
        } catch (RestClientException exception) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "文件服务暂不可用，请稍后重试");
        }
    }

    /**
     * 逻辑删除知识库原件。
     *
     * <p>只调用文件服务的内部删除入口，该入口限定 {@code KNOWLEDGE} 组，因此本方法
     * 不能用来删除头像、工单附件等其它业务文件。删除是幂等操作：文件已被删除时按
     * 成功返回，管理端重复提交不会看到「文件不存在」的错误。</p>
     *
     * @param fileKey 文件键
     * @throws BusinessException 键格式错误、凭据缺失、文件不允许内部删除或文件服务不可用时抛出
     */
    public void deleteKnowledgeFile(String fileKey) {
        // 键必须是 32 位十六进制，避免把任意字符串、URL 或路径片段转发给文件服务。
        String key = FileReferences.normalize(fileKey);
        if (key == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "文件键不能为空");
        }

        // 缺少内部凭据时无法证明调用方身份，宁可失败也不要以匿名身份删除内容。
        if (internalToken == null || internalToken.isBlank()) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "文件内部调用凭据未配置");
        }

        try {
            client.delete().uri("/internal/files/{key}", key)
                    .header("X-Internal-Token", internalToken)
                    .retrieve().toBodilessEntity();
        } catch (HttpClientErrorException.NotFound exception) {
            // 文件已删除：重复删除按幂等成功处理，不向调用方报错。
        } catch (RestClientException exception) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "文件服务暂不可用，请稍后重试");
        }
    }

    /**
     * 按内容封禁文件并删除当前文件键（违规处置专用）。
     *
     * <p>封禁按「内容」生效：文件服务把该内容的对象键写入黑名单，此后同一内容换任何
     * 文件键、传到任何业务位都无法再上传；随后逻辑删除当前文件键，直链立即 404。
     * 幂等约定：目标文件键已删除（重复处置）时按成功返回，调用方无需先查再封。</p>
     *
     * @param fileKey    目标文件键
     * @param reason     封禁原因，空值由文件服务用统一占位兜底
     * @param operatorId 执行处置的管理员用户 ID
     * @throws BusinessException 键格式错误、凭据缺失或文件服务不可用时抛出
     */
    public void banAndDeleteContent(String fileKey, String reason, Long operatorId) {
        // 键必须是 32 位十六进制，避免把任意字符串当作键转发给文件服务。
        String key = FileReferences.normalize(fileKey);
        if (key == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "文件键不能为空");
        }

        // 没有内部凭据就无法证明调用方身份，宁可失败也不要以匿名身份发起封禁。
        if (internalToken == null || internalToken.isBlank()) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "文件内部调用凭据未配置");
        }

        // 组装请求体；原因为空传空串，由文件服务统一占位，避免 Map.of 的空值限制。
        java.util.Map<String, Object> payload = new java.util.HashMap<>();
        payload.put("reason", reason == null ? "" : reason);
        payload.put("operatorId", operatorId);

        JsonNode response;
        try {
            response = client.post().uri("/internal/files/{key}/ban", key)
                    .header("X-Internal-Token", internalToken)
                    .body(payload)
                    .retrieve().body(JsonNode.class);
        } catch (HttpClientErrorException.NotFound exception) {
            // 文件键已删除：重复处置按幂等成功处理，不再向调用方报错。
            return;
        } catch (RestClientException exception) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "文件服务暂不可用，请稍后重试");
        }

        // 非成功响应说明文件服务内部出错；封禁是处置动作，失败必须原样上抛，
        // 否则调用方会清掉引用却没封住内容，留下「还能传回来」的口子。
        if (response == null || !"COMMON_000".equals(response.path("code").asText())) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "封禁文件内容失败，请稍后重试");
        }
    }

    /**
     * 调用文件服务内部接口读取元数据。
     *
     * @param key 文件键
     * @return 元数据节点
     */
    private JsonNode fetchMetadata(String key) {
        JsonNode response;
        try {
            response = client.get().uri("/internal/files/{key}", key)
                    .header("X-Internal-Token", internalToken).retrieve().body(JsonNode.class);
        } catch (HttpClientErrorException.NotFound exception) {
            // 已删除与从未存在统一按 400 处理，避免把内部存在性暴露成可枚举信号。
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "文件不存在或已删除，请重新上传");
        } catch (RestClientException exception) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "文件服务暂不可用，请稍后重试");
        }

        // 非成功响应说明文件服务内部出错，不能当作「校验通过」。
        if (response == null || !"COMMON_000".equals(response.path("code").asText())) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "无法确认文件信息，请稍后重试");
        }
        return response.path("data");
    }

    /**
     * 校验文件归属三元组：上传人、业务类型、业务引用三者都要对上。
     *
     * @param data       文件元数据
     * @param key        文件键
     * @param operatorId 操作者用户 ID
     * @param bizType    业务类型
     * @param bizRef     关联业务主键
     */
    private void requireOwnership(JsonNode data, String key, Long operatorId, String bizType, Long bizRef) {
        // 上传人必须是当前操作者，否则等于允许把他人的文件挂到自己的单据上。
        boolean sameUploader = data.path("uploaderId").isIntegralNumber()
                && data.path("uploaderId").asLong() == operatorId;

        // 业务类型必须与上传时登记的一致，防止拿头像的键去当工单附件。
        boolean sameBizType = bizType.equals(data.path("bizType").asText());

        // 业务引用为空时要求对方也为空；非空时要求数值完全相等。
        boolean sameBizRef;
        if (bizRef == null) {
            sameBizRef = data.path("bizRef").isNull() || data.path("bizRef").isMissingNode();
        } else {
            sameBizRef = data.path("bizRef").isIntegralNumber() && data.path("bizRef").asLong() == bizRef;
        }

        // 键本身也要回比，避免文件服务实现异常时把别的记录当成这一条。
        boolean sameKey = key.equals(data.path("fileKey").asText());

        if (!sameKey || !sameUploader || !sameBizType || !sameBizRef) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN, "文件不属于当前上传操作，请重新上传");
        }
    }

    /**
     * 校验文件所属类型组在调用方接受范围内。
     *
     * @param data          文件元数据
     * @param allowedGroups 调用方接受的类型组
     */
    private void requireGroup(JsonNode data, FileGroup[] allowedGroups) {
        String groupName = data.path("fileGroup").asText();

        // 组名缺失或无法识别说明文件服务版本过旧或契约被改坏，不能猜着放行。
        FileGroup actual = FileGroup.of(groupName);
        if (actual == null) {
            log.warn("文件服务未返回可识别的类型组，fileGroup={}", groupName);
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "无法确认文件类型，请稍后重试");
        }

        // 逐个比对：命中一个即通过。
        for (FileGroup allowed : allowedGroups) {
            if (allowed != actual) {
                continue;
            }

            // 组匹配后再核对 MIME 前缀，挡住「配置把非图片登记进图片组」的事故。
            if (!actual.matchesContentType(data.path("contentType").asText())) {
                break;
            }
            return;
        }

        throw new BusinessException(CommonErrorCode.BAD_REQUEST, acceptedMessage(allowedGroups));
    }

    /**
     * 拼出「本次只接受什么」的提示文案。
     *
     * @param allowedGroups 调用方接受的类型组
     * @return 可直接展示的中文提示
     */
    private String acceptedMessage(FileGroup[] allowedGroups) {
        List<String> labels = new ArrayList<>(allowedGroups.length);
        for (FileGroup group : allowedGroups) {
            // 同一组重复声明时只提示一次。
            if (group != null && !labels.contains(group.label())) {
                labels.add(group.label());
            }
        }
        if (labels.isEmpty()) {
            return "该文件类型不符合本次提交要求";
        }
        if (labels.size() == 1) {
            return "仅支持" + labels.get(0) + "类型的文件";
        }
        return "仅支持" + String.join("或", labels) + "类型的文件";
    }
}
