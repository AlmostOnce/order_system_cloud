package com.hbue.ordering.file.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.file.model.FileBlacklistDO;
import com.hbue.ordering.file.model.FileContent;
import com.hbue.ordering.file.vo.FileBlacklistItemVO;
import com.hbue.ordering.file.vo.FileBlacklistPageVO;

/**
 * 系统管理员图片黑名单管理服务。
 *
 * <p>文件服务的黑名单同时承担两件事：拦截同一内容再次上传，以及让已有引用同步失效。
 * 本服务只负责管理端视角的读取与处置：列表、按图片地址/文件键手动拉黑、解封和
 * 证据预览。角色门禁由 Controller 的 {@code @PreAuthorize} 完成，本层不复制权限判断，
 * 但所有写操作都会把操作者写入黑名单记录，供审计与追溯。</p>
 *
 * <p>预览必须走认证接口：被封图片不能继续公开可读，而 {@code <img>} 无法携带
 * Authorization 头，因此管理端用带令牌的二进制请求取流，再在本地生成对象 URL。</p>
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
public interface FileBlacklistAdminService extends IService<FileBlacklistDO> {

    /**
     * 按条件检索黑名单记录。
     *
     * @param keyword 关键词，匹配对象键、来源文件键或原始文件名；为空表示不筛选
     * @param bizType 业务类型精确筛选；为空表示不限
     * @param status  状态筛选：1 生效、0 已解封；为空表示不限
     * @param cursor  上一页返回的 nextCursor；首屏为 null
     * @param size    每页条数，服务端会收敛到允许区间
     * @return 游标分页的黑名单记录
     * @throws com.hbue.ordering.common.core.exception.BusinessException 游标、状态或条数非法时抛出
     */
    FileBlacklistPageVO list(String keyword, String bizType, Integer status, String cursor, int size);

    /**
     * 按图片地址、32 位文件键或内容摘要手动拉黑。
     *
     * @param operatorId 操作者用户 ID，来自已验签 JWT
     * @param target     图片地址、文件键或 64 位 SHA-256 摘要
     * @param reason     封禁原因，可为空，服务端会补统一占位
     * @return 拉黑后的记录视图
     * @throws com.hbue.ordering.common.core.exception.BusinessException 目标无法解析、文件不存在或不是图片时抛出
     */
    FileBlacklistItemVO ban(Long operatorId, String target, String reason);

    /**
     * 解封一条黑名单记录。
     *
     * <p>解封只恢复来源文件键的引用，其他同内容引用从未被逻辑删除。物理文件在封禁期间
     * 被保留，若文件已因历史原因缺失，则只解除封禁、不恢复引用，并保持幂等。</p>
     *
     * @param operatorId 操作者用户 ID
     * @param id         黑名单记录主键
     * @throws com.hbue.ordering.common.core.exception.BusinessException 记录不存在时抛出
     */
    void revoke(Long operatorId, Long id);

    /**
     * 读取被封图片的原始内容用于管理端预览。
     *
     * @param id 黑名单记录主键
     * @return 内容载体，始终按内联图片返回
     * @throws com.hbue.ordering.common.core.exception.BusinessException 记录不存在或物理文件已缺失时抛出
     */
    FileContent preview(Long id);
}
