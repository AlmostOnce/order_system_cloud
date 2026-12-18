package com.hbue.ordering.file.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.file.model.FileObjectDO;
import com.hbue.ordering.file.model.FileBlacklistDO;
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
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 *
 * @author order-system
 * @date 2026-10-16
 */
public interface FileStorageService extends IService<FileObjectDO> {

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
     * 封禁文件内容（违规处置或管理端手动拉黑），并请求删除当前文件键。
     *
     * <p>默认入口固定为违规处置来源，供内部处置链路使用；管理端手动拉黑调用
     * {@link #banContent(String, String, Long, String)} 并显式传来源，审计才能区分
     * 「系统自动处置」与「管理员主动操作」。</p>
     *
     * @param fileKey    对外文件键
     * @param reason     封禁原因，为空时使用统一占位
     * @param operatorId 执行处置的管理员用户 ID
     */
    default void banContent(String fileKey, String reason, Long operatorId) {
        banContent(fileKey, reason, operatorId, FileBlacklistDO.SOURCE_MODERATION);
    }

    /**
     * 封禁文件内容并返回黑名单记录主键。
     *
     * <p>封禁按「内容」生效：把文件的 {@code object_key}（SHA-256 摘要派生）写入黑名单，
     * 此后同一内容无论用什么文件键、上传到哪个业务位都会被上传拦截拒绝；已有引用在读取
     * 内容时同样返回 403，因此头像、评论图、档口/菜品/餐厅图等所有经过文件服务的图片
     * 都会同步停止加载。重复封禁幂等：已生效时直接返回原记录，不覆盖首次证据。</p>
     *
     * <p>证据保留：封禁只逻辑删除来源文件键，不回收物理文件；黑名单表快照来源文件键、
     * 业务位、上传者、原文件名、MIME 与大小，管理端据此辨认并预览误封图片。解封后
     * 物理文件仍在，可恢复来源引用。</p>
     *
     * <p>连带语义（处置方案已确认接受）：其他用户上传过的相同内容会被一并封禁，
     * 违规内容按「这份内容不允许进入平台」处置，不按上传者区分。</p>
     *
     * @param fileKey    对外文件键；文件记录已逻辑删除时仍可重复封禁
     * @param reason     封禁原因，为空时按来源使用统一占位
     * @param operatorId 执行封禁的管理员用户 ID
     * @param source     封禁来源：{@code MODERATION} 或 {@code ADMIN_MANUAL}
     * @return 黑名单记录主键
     * @throws com.hbue.ordering.common.core.exception.BusinessException 文件不存在、非图片或参数非法时抛出
     */
    Long banContent(String fileKey, String reason, Long operatorId, String source);
}
