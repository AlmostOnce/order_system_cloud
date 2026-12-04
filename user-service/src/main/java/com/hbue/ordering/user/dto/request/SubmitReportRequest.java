package com.hbue.ordering.user.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 学生提交举报的请求体。
 *
 * <p>{@code targetId} 必须是公开标识：评论传评论 ID，头像/昵称传头像 URL 或展示昵称文本；
 * 不接收内部数字主键。{@code targetContent} 是举报人当时看到的内容快照，用于管理员在对象被编辑或撤回后
 * 仍能知道被举报的是什么；服务端只做格式与枚举校验，不凭请求体相信对象一定存在。</p>
 *
 * @param targetType    举报对象类型
 * @param targetId      对象公开标识
 * @param reportType    举报类型
 * @param targetContent 被举报内容快照：评论正文、头像 URL 或昵称文本
 * @param sourceDiscussionId 举报入口所在的评论标识：头像与昵称举报靠它反查作者，评论举报可省略
 * @param reason        补充说明，可空
 * @author order-system
 * @date 2026-12-03
 */
public record SubmitReportRequest(
        @NotBlank @Size(max = 24) String targetType,
        @NotBlank @Size(max = 512) String targetId,
        @NotBlank @Size(max = 32) String reportType,
        @NotBlank @Size(max = 1000) String targetContent,
        @Size(max = 64) String sourceDiscussionId,
        @Size(max = 500) String reason
) {
}
