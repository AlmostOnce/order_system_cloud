package com.hbue.ordering.user.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.vo.AdminUserDirectorySummaryVO;
import com.hbue.ordering.user.vo.AdminUserPageVO;
import com.hbue.ordering.user.vo.AdminUserSummaryVO;

/**
 * 管理端账号检索业务服务。
 *
 * <p>提供两条只读检索能力，区别在于调用者能看到的账号集合：
 * 系统管理员可按角色、状态、关键词检索全平台账号；餐厅经理与总经理在授予
 * 数据范围前检索候选用户，其中总经理可检索全平台，餐厅经理只能检索到
 * “已持有本餐厅（或其下属档口）范围”的账号。任何检索都不返回密码、支付密码、
 * 完整邮箱等敏感字段，也不承担改角色、改状态、写范围的职责。</p>
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 *
 * @author order-system
 * @date 2026-11-28
 */
public interface UserDirectoryService extends IService<UserDO> {

    /**
     * 系统管理员检索账号目录。
     *
     * @param operatorId 操作者用户 ID，来自已验签 JWT
     * @param keyword    关键词，匹配用户名、邮箱或完整用户号；为空表示不筛选
     * @param userUuid   账号对外标识精确筛选；为空表示不限。用于从举报受理等管理页
     *                   跳转过来时只显示被定位的那一个账号，不作为新的检索维度暴露在页面上
     * @param roleCode   角色编码筛选；为空表示不限角色
     * @param status     账号状态筛选：1 启用、0 禁用；为空表示不限状态
     * @param cursor     上一页返回的 nextCursor；首屏为 null
     * @param size       每页条数，服务端会限制在允许区间内
     * @return 游标分页的账号摘要
     * @throws com.hbue.ordering.common.core.exception.BusinessException 操作者无效、角色编码未知、状态或游标非法时抛出
     */
    AdminUserPageVO listDirectory(
            Long operatorId,
            String keyword,
            String userUuid,
            String roleCode,
            Integer status,
            String cursor,
            int size
    );

    /**
     * 导出系统管理员可见的账号目录。
     *
     * <p>筛选条件与 {@link #listDirectory} 完全一致，返回的摘要也复用同一套脱敏规则：
     * 不返回内部主键、密码哈希与完整邮箱。为保证导出文件可被人看懂又不扩大敏感信息面，
     * 邮箱只给脱敏值，批量导入也不能用脱敏邮箱回写，必须使用用户号。</p>
     *
     * <p>导出是批量外带账号数据的通道，条数上限由调用方在服务端固定收敛；
     * 超出上限返回 409 而不是静默截断，避免管理员拿到一份看起来完整却少行的文件。</p>
     *
     * @param operatorId 操作者用户 ID
     * @param keyword    关键词，可为空
     * @param userUuid   账号对外标识精确筛选，可为空；与列表使用同一条件，避免页面
     *                   已定位到单个账号时导出仍是整份目录
     * @param roleCode   角色编码筛选，可为空
     * @param status     状态筛选：1 启用、0 禁用，可为空
     * @return 按用户 ID 倒序排列的脱敏账号摘要
     * @throws com.hbue.ordering.common.core.exception.BusinessException 操作者无效、筛选非法或结果超过导出上限时抛出
     */
    java.util.List<AdminUserSummaryVO> exportDirectory(
            Long operatorId,
            String keyword,
            String userUuid,
            String roleCode,
            Integer status
    );

    /**
     * 按勾选账号导出账号信息。
     *
     * <p>与 {@link #exportDirectory} 共用脱敏转换：邮箱仍是脱敏值，内部主键不出现在结果中。
     * 与筛选导出的区别是目标集合由管理员逐行勾选，不再受当前页限制；结果按勾选顺序返回，
     * 页面上怎么选，文件里就怎么排。已注销账号无法解析时整份导出失败，不静默少行。</p>
     *
     * <p>条数上限与筛选导出一致（5000），超出返回 409 让管理员减少勾选，
     * 不截断成一份看起来完整却少行的文件。</p>
     *
     * @param operatorId 操作者用户 ID
     * @param userUuids  勾选账号的对外标识
     * @return 按勾选顺序排列的脱敏账号摘要
     * @throws com.hbue.ordering.common.core.exception.BusinessException 操作者无效、标识非法、账号缺失或超过导出上限时抛出
     */
    java.util.List<AdminUserSummaryVO> exportSelectedAccounts(
            Long operatorId,
            java.util.List<String> userUuids
    );

    /**
     * 业务角色检索可授予数据范围的候选账号。
     *
     * <p>总经理（持有全平台范围）可检索全平台账号；餐厅经理只能检索到已经持有
     * 本餐厅或其下属档口范围的账号，用于在既有协作关系内继续授予/调整范围。
     * 两条路径都只返回可持有业务范围的档口负责人、餐厅经理与总经理，顾客和
     * 系统管理员不会出现在候选中。该收敛口径避免餐厅经理借此接口枚举全平台账号。</p>
     *
     * @param operatorId 操作者用户 ID，来自已验签 JWT
     * @param keyword    关键词，匹配用户名、邮箱或完整用户号；为空表示不筛选
     * @param cursor     上一页返回的 nextCursor；首屏为 null
     * @param size       每页条数，服务端会限制在允许区间内
     * @return 游标分页的候选账号摘要
     * @throws com.hbue.ordering.common.core.exception.BusinessException 操作者无效或游标非法时抛出
     */
    AdminUserPageVO listScopeCandidates(
            Long operatorId,
            String keyword,
            String cursor,
            int size
    );

    /**
     * 汇总系统管理员可见的全部账号。
     *
     * <p>用于账号治理页与系统管理员工作台的概览卡：一次聚合返回总数、启用、
     * 封禁、管理角色、角色分布和近 7 日新增，不再让前端逐页拉取游标目录后
     * 本地统计。统计口径固定为未软删除账号；计算在数据库完成，账号量增长时
     * 响应大小保持常量级。</p>
     *
     * @param operatorId 操作者用户 ID，来自已验签 JWT
     * @return 账号目录汇总
     * @throws com.hbue.ordering.common.core.exception.BusinessException 操作者无效时抛出
     */
    AdminUserDirectorySummaryVO summarizeDirectory(Long operatorId);

    /**
     * 按内部用户主键批量读取账号摘要。
     *
     * <p>用于管理端把文件黑名单里的上传者/操作者 ID 解析成可读姓名。返回字段只有
     * 定位与展示所需的最少信息，包含已注销账号：被封图片可能来自已注销账号，
     * 页面需要明确显示「账号已注销」。找不到的 ID 不会出现在结果中，调用方自行
     * 决定如何展示缺失项。</p>
     *
     * @param operatorId 操作者用户 ID，来自已验签 JWT
     * @param ids        用户主键集合；空集合直接返回空结果
     * @return 账号摘要
     * @throws com.hbue.ordering.common.core.exception.BusinessException 操作者无效、标识非法或数量超过上限时抛出
     */
    java.util.List<com.hbue.ordering.user.vo.UserAccountBriefVO> briefAccounts(
            Long operatorId,
            java.util.List<Long> ids
    );
}
