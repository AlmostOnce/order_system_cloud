package com.hbue.ordering.ai.mapper;

import com.hbue.ordering.ai.model.AiPromptTemplateDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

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
public interface AiPromptTemplateMapper {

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
}
