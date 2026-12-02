package com.hbue.ordering.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.user.model.UserViolationDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 违规前科记录数据访问接口（违规处置方案 §3.1，表 user_violation）。
 *
 * <p>只承载升级制的两个动作：插入一条前科、统计某人某类 30 天窗口内的前科条数。
 * 窗口用数据库服务器时间 NOW() 计算，不信任应用服务器时钟；复合索引
 * {@code (user_id, type, created_at)} 恰好覆盖统计查询的过滤与范围条件。</p>
 *
 * @author order-system
 * @date 2026-12-02
 */
@Mapper
public interface UserViolationMapper extends BaseMapper<UserViolationDO> {

    /**
     * 统计某用户某类违规在最近 30 天内的前科条数（不含本次正在处置的这条）。
     *
     * <p>由 {@code resetUserAvatar} 在写入本次前科**之前**调用：返回 0 表示首违
     * （警告），大于等于 1 表示 30 天内再犯（自动封 7 天）。窗口外的历史前科
     * 不参与计数，与人工量刑直觉一致。</p>
     *
     * @param userId 用户 ID
     * @param type   违规类型（当前仅 AVATAR）
     * @return 30 天窗口内的前科条数
     */
    @Select("""
            SELECT COUNT(*) FROM user_violation
            WHERE user_id = #{userId}
              AND type = #{type}
              AND created_at > NOW() - INTERVAL 30 DAY
            """)
    long countRecentViolations(@Param("userId") Long userId, @Param("type") String type);
}
