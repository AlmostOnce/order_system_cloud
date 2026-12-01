package com.hbue.ordering.support.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.web.media.FileGroup;
import com.hbue.ordering.common.web.media.ManagedFileClient;
import com.hbue.ordering.support.service.SupportImageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 反馈图片校验与展示地址派生实现。
 *
 * <p>工单只保存文件键，不保存可伪造的外部地址。提交与补充前逐个调用文件服务确认图片由当前
 * 操作者以 SUPPORT_IMAGE 类型上传、bizRef 为空，且属于图片组；任何一张不满足即整体拒绝。
 * 详情返回时再按文件键派生网关下的相对内容地址，客户端可自行拼接当前主机。</p>
 *
 * <p>这里是类型组校验的第一个接入点：声明 {@link FileGroup#IMAGE} 而不是在本地再维护一份
 * 图片 MIME 清单，文件服务以后调整图片组包含的格式时，本服务不需要跟着改。</p>
 */
@Service
public class SupportImageServiceImpl implements SupportImageService {

    /**
     * 当前类日志对象，用于记录历史图片列损坏等异常数据。
     */
    private static final Logger log = LoggerFactory.getLogger(SupportImageServiceImpl.class);

    /**
     * 工单图片在文件服务中的业务类型。
     */
    private static final String SUPPORT_IMAGE_BIZ_TYPE = "SUPPORT_IMAGE";

    /**
     * 单次提交允许的最大图片数量，与前端和数据库约束保持一致。
     */
    private static final int MAX_IMAGE_COUNT = 3;

    /**
     * 文件归属校验客户端。
     */
    private final ManagedFileClient managedFileClient;

    /**
     * JSON 序列化组件，用于读写数据库中的图片键数组。
     */
    private final ObjectMapper objectMapper;

    /**
     * 创建图片服务。
     *
     * @param managedFileClient 文件归属校验客户端
     * @param objectMapper      应用共享 JSON 序列化组件
     */
    public SupportImageServiceImpl(ManagedFileClient managedFileClient, ObjectMapper objectMapper) {
        this.managedFileClient = managedFileClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 去重、限流并校验图片归属。
     *
     * <p>任一键校验失败直接抛出业务异常，调用方不应在失败后继续写工单，否则会留下指向他人
     * 文件的引用。</p>
     */
    @Override
    public List<String> validateAndNormalize(List<String> rawKeys, Long uploaderId) {
        if (rawKeys == null || rawKeys.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> uniqueKeys = new LinkedHashSet<>();
        for (String rawKey : rawKeys) {
            if (rawKey == null || rawKey.isBlank()) {
                throw new BusinessException(CommonErrorCode.BAD_REQUEST, "图片文件键不能为空");
            }
            uniqueKeys.add(rawKey.trim());
        }
        if (uniqueKeys.size() > MAX_IMAGE_COUNT) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "最多上传 3 张图片");
        }
        List<String> normalizedKeys = new ArrayList<>(uniqueKeys.size());
        for (String key : uniqueKeys) {
            // 文件服务会同时校验格式、上传人、业务类型、bizRef 是否为空，以及是否属于图片组。
            normalizedKeys.add(managedFileClient.requireFileKey(
                    key, uploaderId, SUPPORT_IMAGE_BIZ_TYPE, null, FileGroup.IMAGE));
        }
        return List.copyOf(normalizedKeys);
    }

    /**
     * 将文件键列表序列化为数据库 JSON 数组。
     */
    @Override
    public String toJson(List<String> keys) {
        try {
            return objectMapper.writeValueAsString(keys == null ? List.of() : keys);
        } catch (JsonProcessingException exception) {
            // 文件键均为简单字符串，序列化失败说明运行环境异常，不能静默写入空数组。
            throw new IllegalStateException("序列化工单图片文件键失败", exception);
        }
    }

    /**
     * 解析数据库中的图片键 JSON 数组。
     *
     * <p>历史数据损坏时返回空列表并记录告警日志：图片缺失不应阻断工单主体展示，但必须留下
     * 可排查的记录，否则前端"静默无图"将无法定位。</p>
     */
    @Override
    public List<String> parseKeys(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<String> keys = objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
            return keys == null ? List.of() : keys;
        } catch (JsonProcessingException exception) {
            log.warn("工单图片文件键解析失败，按无图片处理，原始内容长度={}", json.length(), exception);
            return List.of();
        }
    }

    /**
     * 把文件键派生为网关下的相对内容地址。
     */
    @Override
    public List<String> toDisplayUrls(List<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return List.of();
        }
        List<String> urls = new ArrayList<>(keys.size());
        for (String key : keys) {
            urls.add("/api/files/" + key + "/content");
        }
        return urls;
    }
}
