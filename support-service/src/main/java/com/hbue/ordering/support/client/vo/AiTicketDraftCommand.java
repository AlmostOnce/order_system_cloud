package com.hbue.ordering.support.client.vo;

import java.util.List;

/**
 * 调 ai-service 生成工单分类建议与回复草稿的请求体。
 *
 * @param operatorUserId    处理人员工内部编号
 * @param ticketType        工单类型 DINING / SOFTWARE
 * @param currentCategory   工单当前分类编码
 * @param allowedCategories 该类型允许的分类编码与中文名白名单
 * @param problemText       当前工单脱敏问题文本
 * @param similarReferences 已按操作者范围过滤的相似工单参考
 */
public record AiTicketDraftCommand(
        Long operatorUserId,
        String ticketType,
        String currentCategory,
        List<CategoryOption> allowedCategories,
        String problemText,
        List<SimilarReference> similarReferences) {

    /**
     * 分类白名单项。
     *
     * @param code  分类编码
     * @param label 分类中文名
     */
    public record CategoryOption(String code, String label) {
    }

    /**
     * 相似工单参考片段。
     *
     * @param categoryLabel 分类中文名
     * @param problemText   脱敏问题摘要
     * @param staffReply    历史员工公开回复摘要（可空）
     */
    public record SimilarReference(String categoryLabel, String problemText, String staffReply) {
    }
}
