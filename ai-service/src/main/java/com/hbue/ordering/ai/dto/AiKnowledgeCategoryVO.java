package com.hbue.ordering.ai.dto;

/**
 * 知识分类下拉项。
 *
 * <p>{@code code} 是台账存储值与向量检索过滤条件，必须原样提交；{@code label} 只用于
 * 管理端展示。两者分开返回，避免把中文写进数据库后过滤条件对不上。</p>
 *
 * @param code 分类编码
 * @param label 分类中文名称，未配置时退回编码
 * @author order-system
 * @date 2026-12-22
 */
public record AiKnowledgeCategoryVO(String code, String label) {
}
