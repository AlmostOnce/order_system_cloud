package com.hbue.ordering.user.service;

import com.hbue.ordering.user.dto.request.ResolveReportRequest;
import com.hbue.ordering.user.dto.request.SubmitReportRequest;
import com.hbue.ordering.user.vo.ReportItemVO;
import com.hbue.ordering.user.vo.ReportSummaryVO;

import java.util.List;

/**
 * 内容举报队列服务契约。
 *
 * @author order-system
 * @date 2026-12-03
 */
public interface ContentReportService {

    /**
     * 提交一条举报，并为每个启用系统管理员发一条站内信。
     *
     * @param reporterId 举报人内部 ID
     * @param request    举报请求
     */
    void submit(Long reporterId, SubmitReportRequest request);

    /**
     * 查询按累计次数倒序的举报队列。
     *
     * @param status     状态过滤，可空
     * @param targetType 对象类型过滤，可空
     * @return 聚合后的队列
     */
    List<ReportItemVO> list(String status, String targetType);

    /**
     * 读取队列概览：待受理、处理中、今日处置与累计条数。
     *
     * @return 概览计数
     */
    ReportSummaryVO summary();

    /**
     * 按对象更新队列状态。
     *
     * @param request    对象与目标状态
     * @param operatorId 操作管理员 ID
     */
    void resolve(ResolveReportRequest request, Long operatorId);
}
