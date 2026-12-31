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
     * <p>返回结果按受理方的角色与数据范围收敛：系统管理员看到全部类型，
     * 总经理与食堂经理只看到评论类，且食堂经理限于本餐厅来源。</p>
     *
     * @param status     状态过滤，可空
     * @param targetType 对象类型过滤，可空
     * @param scope      受理方身份
     * @return 聚合后的队列
     */
    List<ReportItemVO> list(String status, String targetType, ReportOperatorScope scope);

    /**
     * 读取队列概览：待受理、处理中、今日处置与累计条数。
     *
     * <p>与队列列表同口径，保证页头角标与列表行数一致。</p>
     *
     * @param scope 受理方身份
     * @return 概览计数
     */
    ReportSummaryVO summary(ReportOperatorScope scope);

    /**
     * 按对象更新队列状态，可选同时执行一次内容处置动作。
     *
     * <p>处置动作先执行、状态后变更：动作失败时抛出异常，状态保持不变，
     * 不会出现「显示已处置但内容仍然可见」的半状态。</p>
     *
     * @param request 对象、目标状态与可选处置动作
     * @param scope   受理方身份
     */
    void resolve(ResolveReportRequest request, ReportOperatorScope scope);
}
