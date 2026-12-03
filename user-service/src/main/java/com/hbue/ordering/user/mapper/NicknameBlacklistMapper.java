package com.hbue.ordering.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.user.model.NicknameBlacklistDO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 昵称黑名单词条数据访问接口（违规昵称处置方案 §4.3，表 nickname_blacklist）。
 *
 * <p>只放高频与需要精确条件的动作：按匹配键查重（录入去重）、查全量生效词条
 * （匹配用，词条量级几十到几百条，全表读后内存 contains 即可，不做缓存）、
 * 物理删除。列表检索（关键词、启停过滤）走 MyBatis-Plus Wrapper 组合条件。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Mapper
public interface NicknameBlacklistMapper extends BaseMapper<NicknameBlacklistDO> {

    /**
     * 按匹配键查词条，录入去重用。
     *
     * <p>唯一键 {@code uk_nickname_blacklist_normalized} 保证并发不重复；
     * 这里前置查一次是为了把「词条已存在（含空格或全角变体）」转成可理解的 409，
     * 而不是让用户面对裸的唯一键冲突。</p>
     *
     * @param normalized 规范化后的匹配键
     * @return 命中的词条；不存在返回 null
     */
    @Select("SELECT id, term, normalized, source, enabled, note, operator_id, created_at, updated_at "
            + "FROM nickname_blacklist WHERE normalized = #{normalized}")
    NicknameBlacklistDO selectByNormalized(@Param("normalized") String normalized);

    /**
     * 查全部生效词条，昵称黑名单匹配用。
     *
     * <p>只在「本人改昵称/注册」时调用，量级几十到几百条、暴力 contains
     * 微秒级完成，刻意不做缓存——词库改动立即生效，避免"停用了词条还能命中"的窗口。</p>
     *
     * @return 生效词条列表
     */
    @Select("SELECT id, term, normalized, source, enabled, note, operator_id, created_at, updated_at "
            + "FROM nickname_blacklist WHERE enabled = 1")
    java.util.List<NicknameBlacklistDO> selectAllEnabled();

    /**
     * 物理删除词条（黑名单页的删除动作）。
     *
     * @param id 词条 ID
     * @return 受影响行数
     */
    @Delete("DELETE FROM nickname_blacklist WHERE id = #{id}")
    int deleteById(@Param("id") Long id);
}
