package com.hbue.ordering.user.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.user.model.ContentReportDO;
import com.hbue.ordering.user.dto.request.ResolveReportRequest;
import com.hbue.ordering.user.dto.request.SubmitReportRequest;
import com.hbue.ordering.user.vo.ReportItemVO;
import com.hbue.ordering.user.vo.ReportSummaryVO;

import java.util.List;

/**
 * 内容举报队列服务契约。
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
public interface ContentReportService extends IService<ContentReportDO> {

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
