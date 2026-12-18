package com.hbue.ordering.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.ai.model.AiPromptTemplateDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * Prompt 模板数据访问。
 *
 * <p>只提供读取当前启用版本的方法；Prompt 的发布、归档属于后续管理能力，当前由
 * 运维通过迁移脚本或 SQL 维护。查询固定按版本号倒序取第一条，多个 ACTIVE 时取
 * 版本最大的，保证行为确定而不依赖数据库返回顺序。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Mapper
public interface AiPromptTemplateMapper extends BaseMapper<AiPromptTemplateDO> {

    /**
     * 查询某编码当前启用的最新版本 Prompt。
     *
     * @param code Prompt 编码（当前等于场景编码）
     * @return 启用的模板；没有 ACTIVE 版本时返回 null
     */
    @Select("""
            SELECT * FROM ai_prompt_template
            WHERE code = #{code} AND status = 'ACTIVE'
            ORDER BY version DESC
            LIMIT 1
            """)
    AiPromptTemplateDO selectActive(@Param("code") String code);

    /**
     * 读取某场景的全部 Prompt 版本，供管理端列表展示。
     *
     * @param code Prompt 编码（当前等于场景编码）
     * @return 版本列表，按版本号倒序
     */
    @Select("SELECT * FROM ai_prompt_template WHERE code = #{code} ORDER BY version DESC")
    List<AiPromptTemplateDO> selectByCode(@Param("code") String code);

    /**
     * 读取全部场景的 Prompt 版本，供管理端总览。
     *
     * @return 版本列表，按编码与版本号排序
     */
    @Select("SELECT * FROM ai_prompt_template ORDER BY code, version DESC")
    List<AiPromptTemplateDO> selectAll();

    /**
     * 读取某场景当前最大版本号。
     *
     * @param code Prompt 编码
     * @return 最大版本号；没有版本时返回 0
     */
    @Select("SELECT COALESCE(MAX(version), 0) FROM ai_prompt_template WHERE code = #{code}")
    int selectMaxVersion(@Param("code") String code);

    /**
     * 按主键读取 Prompt 版本。
     *
     * @param id 主键
     * @return Prompt 行；不存在时返回 null
     */
    @Select("SELECT * FROM ai_prompt_template WHERE id = #{id}")
    AiPromptTemplateDO selectById(@Param("id") Long id);

    /**
     * 插入新的 Prompt 版本；主键回填到 {@code row.id}。
     *
     * @param row 待插入行
     * @return 受影响行数
     */
    @Insert("""
            INSERT INTO ai_prompt_template (code, version, content, status, remark)
            VALUES (#{code}, #{version}, #{content}, #{status}, #{remark})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(AiPromptTemplateDO row);

    /**
     * 把某场景所有 ACTIVE 版本改为 ARCHIVED。
     *
     * <p>启用新版本前必须先归档旧版本，保证任一时刻最多只有一个 ACTIVE；
     * 与启用操作放在同一事务中，避免中途失败留下两个 ACTIVE。</p>
     *
     * @param code Prompt 编码
     * @return 受影响行数
     */
    @Update("UPDATE ai_prompt_template SET status = 'ARCHIVED' WHERE code = #{code} AND status = 'ACTIVE'")
    int archiveActiveByCode(@Param("code") String code);

    /**
     * 按主键把指定版本置为 ACTIVE。
     *
     * @param id 主键
     * @return 受影响行数
     */
    @Update("UPDATE ai_prompt_template SET status = 'ACTIVE' WHERE id = #{id}")
    int activateById(@Param("id") Long id);
}
