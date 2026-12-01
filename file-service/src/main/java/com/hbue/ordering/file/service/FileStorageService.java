package com.hbue.ordering.file.service;

import com.hbue.ordering.file.model.FileContent;
import com.hbue.ordering.file.vo.FileMetaVO;
import com.hbue.ordering.file.vo.FileUploadVO;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 文件存储业务接口。
 *
 * <p>串联类型授权、内容摘要、存储介质读写与元数据落库，对上层暴露上传、查询、
 * 内容读取与逻辑删除四个能力；归属与角色判定也在此层完成。</p>
 *
 * @author order-system
 * @date 2026-10-16
 */
public interface FileStorageService {

    /**
     * 校验并保存上传文件，同时登记文件元数据。
     *
     * <p>校验顺序：文件非空 → 业务类型已登记 → 账号角色允许上传该类型组
     * → 大小未超过该组上限 → 魔数识别出的格式在该组允许列表内。</p>
     *
     * @param file       上传的文件
     * @param bizType    业务类型，为空时缺省为 OTHER；未登记的类型一律拒绝
     * @param bizRef     关联业务主键，可为空
     * @param uploaderId 上传者用户 ID
     * @param roles      上传者的角色编码，用于类型组的上传角色限制
     * @return 上传结果
     */
    FileUploadVO upload(
            MultipartFile file,
            String bizType,
            Long bizRef,
            Long uploaderId,
            List<String> roles
    );

    /**
     * 按文件键查询文件元数据。
     *
     * @param fileKey 对外文件键
     * @return 文件元数据
     */
    FileMetaVO getMeta(String fileKey);

    /**
     * 按文件键读取文件内容。
     *
     * @param fileKey 对外文件键
     * @return 文件内容载体
     */
    FileContent loadContent(String fileKey);

    /**
     * 逻辑删除文件记录，不清理物理文件。
     *
     * @param fileKey     对外文件键
     * @param operatorId  操作者用户 ID
     * @param systemAdmin 操作者是否为系统管理员
     */
    void delete(String fileKey, Long operatorId, boolean systemAdmin);

    /**
     * 封禁文件内容并删除当前文件键（违规处置专用，仅供内部调用）。
     *
     * <p>封禁按「内容」生效：把文件的 {@code object_key}（SHA-256 摘要派生）写入黑名单，
     * 此后同一内容无论用什么文件键、上传到哪个业务位都会被上传拦截拒绝；随后逻辑删除
     * 当前文件键并按引用情况回收物理文件，直链访问立即 404。重复封禁幂等。
     * 连带语义：其他用户上传过的相同内容会被一并封禁，处置方案已确认接受。</p>
     *
     * @param fileKey    对外文件键
     * @param reason     封禁原因，为空时使用统一占位
     * @param operatorId 执行处置的管理员用户 ID
     */
    void banContent(String fileKey, String reason, Long operatorId);
}
