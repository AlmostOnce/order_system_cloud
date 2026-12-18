package com.hbue.ordering.user.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.user.client.AdminReportNotificationClient;
import com.hbue.ordering.user.client.CommentAuthorClient;
import com.hbue.ordering.user.dto.request.ResolveReportRequest;
import com.hbue.ordering.user.dto.request.SubmitReportRequest;
import com.hbue.ordering.user.mapper.ContentReportMapper;
import com.hbue.ordering.user.mapper.UserMapper;
import com.hbue.ordering.user.model.ContentReportDO;
import com.hbue.ordering.user.model.ReportAggregateDO;
import com.hbue.ordering.user.model.ReportStatus;
import com.hbue.ordering.user.model.ReportSummaryDO;
import com.hbue.ordering.user.model.ReportTargetType;
import com.hbue.ordering.user.model.ReportType;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.service.ContentReportService;
import com.hbue.ordering.user.vo.ReportItemVO;
import com.hbue.ordering.user.vo.ReportSummaryVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 内容举报队列服务实现。
 *
 * <p>每次有效举报写一行明细，累计次数取 COUNT(*)，不维护独立计数器。
 * 写入与通知放在同一事务：通知失败则举报回滚，用户重试时由唯一键与通知幂等键收敛，
 * 不会出现"举报记了但管理员没收到"的半状态。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Service
public class ContentReportServiceImpl
        extends ServiceImpl<ContentReportMapper, ContentReportDO>
        implements ContentReportService {

    private static final Logger log = LoggerFactory.getLogger(ContentReportServiceImpl.class);

    private final ContentReportMapper reportMapper;
    private final UserMapper userMapper;
    private final AdminReportNotificationClient notificationClient;
    private final CommentAuthorClient commentAuthorClient;
    private final String internalToken;

    public ContentReportServiceImpl(ContentReportMapper reportMapper,
                                    UserMapper userMapper,
                                    AdminReportNotificationClient notificationClient,
                                    CommentAuthorClient commentAuthorClient,
                                    @Value("${internal.scope.token:}") String internalToken) {
        this.reportMapper = reportMapper;
        this.userMapper = userMapper;
        this.notificationClient = notificationClient;
        this.commentAuthorClient = commentAuthorClient;
        this.internalToken = internalToken;
    }

    @Override
    @Transactional
    public void submit(Long reporterId, SubmitReportRequest request) {
        if (reporterId == null || reporterId <= 0) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "未登录或登录已过期");
        }
        if (request == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "举报请求不能为空");
        }
        ReportTargetType target = ReportTargetType.from(request.targetType());
        ReportType type = ReportType.from(request.reportType());
        String targetId = normalizeTargetId(request.targetId(), target);
        String targetContent = normalizeTargetContent(request.targetContent(), targetId);
        String reason = request.reason() == null ? "" : request.reason().trim();
        if (reason.length() > 500) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "举报说明不能超过 500 字");
        }

        if (reportMapper.countByReporterAndTarget(reporterId, target.name(), targetId) > 0) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "你已经举报过该内容，请勿重复提交");
        }

        ContentReportDO report = new ContentReportDO();
        report.setReporterId(reporterId);
        report.setTargetType(target.name());
        report.setTargetId(targetId);
        report.setTargetContent(targetContent);
        TargetUser targetUser = resolveTargetUser(target, targetId, request.sourceDiscussionId());
        report.setTargetUserUuid(targetUser.uuid());
        report.setTargetUserName(targetUser.name());
        report.setReportType(type.name());
        report.setReason(reason);
        report.setStatus(ReportStatus.PENDING.name());
        try {
            reportMapper.insert(report);
        } catch (DuplicateKeyException exception) {
            // 唯一键兜底并发重复提交：把数据库异常转成可理解的业务提示。
            throw new BusinessException(CommonErrorCode.CONFLICT, "你已经举报过该内容，请勿重复提交");
        }

        long total = reportMapper.countByTarget(target.name(), targetId);
        List<Long> adminIds = userMapper.selectActiveSystemAdminIds();
        if (adminIds == null || adminIds.isEmpty()) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE,
                    "当前没有可接收举报的系统管理员，请稍后重试");
        }
        for (Long adminId : adminIds) {
            notifyAdmin(adminId, report.getId(), target, type, targetId, targetContent, total);
        }
    }

    /**
     * 给单个管理员写一条举报通知；失败抛出让整笔举报回滚。
     */
    private void notifyAdmin(Long adminId, Long reportId, ReportTargetType target,
                             ReportType type, String targetId, String targetContent, long total) {
        Map<String, Object> body = new HashMap<>();
        body.put("recipientId", adminId);
        body.put("eventId", "content-report:" + reportId);
        body.put("targetType", target.name());
        body.put("targetId", targetId);
        body.put("targetContent", targetContent);
        body.put("reportType", type.name());
        body.put("reportCount", total);
        ApiResponse<Void> response = notificationClient.sendAdminReport(internalToken, body);
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE,
                    "举报通知发送失败，请稍后重试");
        }
        log.info("举报通知已提交，reportId={}, adminId={}, type={}", reportId, adminId, type.name());
    }

    /**
     * 只接受公开标识：评论 ID、头像 URL 或昵称文本。
     *
     * <p>不要求必须是 UUID：评论页能直接拿到的是展示名与头像地址，强求内部用户 UUID
     * 会逼前端再开一批跨服务接口；管理员按这些公开标识仍可定位并处置。</p>
     */
    private String normalizeTargetId(String value, ReportTargetType target) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "举报对象标识不能为空");
        }
        return value.trim();
    }

    /**
     * 规范被举报内容快照。
     *
     * <p>头像/昵称的快照与公开标识相同，评论的快照是举报人当时看到的正文。
     * 老客户端未带快照时退回标识，保证消息与受理页不会空白。</p>
     */
    private String normalizeTargetContent(String value, String targetId) {
        if (value == null || value.isBlank()) {
            return targetId;
        }
        return value.trim();
    }

    /**
     * 反查被举报内容的作者。
     *
     * <p>评论举报以 {@code targetId} 作为评论标识；头像与昵称举报本身不含作者标识，
     * 由学生端回传举报入口所在的评论标识（{@code sourceDiscussionId}）。任一步失败都
     * 返回空结果，举报照常受理——队列里仍有内容快照，只是不能一键跳到账号页。</p>
     *
     * <p>放在举报事务内是刻意的：反查只读、耗时一次内部调用，换来的是写入时就把
     * 作者固化下来；若改为事后补查，评论被撤回后作者就再也找不到了。</p>
     *
     * @param target             举报对象类型
     * @param targetId           对象公开标识
     * @param sourceDiscussionId 举报入口所在的评论标识，可空
     * @return 作者标识；未定位时 uuid 为 null
     */
    private TargetUser resolveTargetUser(ReportTargetType target, String targetId, String sourceDiscussionId) {
        String discussionId = target == ReportTargetType.COMMENT ? targetId : sourceDiscussionId;
        if (discussionId == null || discussionId.isBlank()) {
            return TargetUser.EMPTY;
        }
        try {
            ApiResponse<Map<String, Object>> response =
                    commentAuthorClient.findAuthor(internalToken, discussionId.trim());
            if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                    || response.getData() == null) {
                return TargetUser.EMPTY;
            }
            Object raw = response.getData().get("authorId");
            if (!(raw instanceof Number number)) {
                return TargetUser.EMPTY;
            }
            UserDO author = userMapper.selectById(number.longValue());
            if (author == null) {
                return TargetUser.EMPTY;
            }
            return new TargetUser(
                    author.getUserUuid(),
                    author.getUsername() == null ? "" : author.getUsername()
            );
        } catch (RuntimeException exception) {
            // 反查失败不阻断举报：管理员仍可按内容快照受理，只是缺少一键处置入口。
            log.warn("举报作者反查失败，按未定位保存 discussionId={}", discussionId, exception);
            return TargetUser.EMPTY;
        }
    }

    /** 反查结果：uuid 为 null 表示未定位，name 为空串。 */
    private record TargetUser(String uuid, String name) {
        private static final TargetUser EMPTY = new TargetUser(null, "");
    }

    @Override
    public List<ReportItemVO> list(String status, String targetType) {
        String normalizedStatus = status == null || status.isBlank() ? null : status.trim().toUpperCase();
        String normalizedTargetType = targetType == null || targetType.isBlank()
                ? null : targetType.trim().toUpperCase();
        if (normalizedStatus != null) {
            ReportStatus.from(normalizedStatus);
        }
        if (normalizedTargetType != null) {
            ReportTargetType.from(normalizedTargetType);
        }

        List<ReportAggregateDO> rows = reportMapper.selectAggregates(normalizedStatus, normalizedTargetType);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<ReportItemVO> result = new ArrayList<>(rows.size());
        for (ReportAggregateDO row : rows) {
            ReportTargetType target = ReportTargetType.from(row.getTargetType());
            ReportStatus current = statusFromRank(row.getStatusRank());
            result.add(new ReportItemVO(
                    target.name(),
                    target.label(),
                    row.getTargetId(),
                    row.getTargetContent() == null ? "" : row.getTargetContent(),
                    row.getTargetUserUuid(),
                    row.getTargetUserName() == null ? "" : row.getTargetUserName(),
                    row.getReporterCount() == null ? 0L : row.getReporterCount(),
                    typeLabels(row.getReportTypes()),
                    row.getReportCount() == null ? 0L : row.getReportCount(),
                    current.name(),
                    current.label(),
                    row.getLastReportedAt()
            ));
        }
        return result;
    }

    @Override
    public ReportSummaryVO summary() {
        ReportSummaryDO row = reportMapper.selectSummary();
        if (row == null) {
            return new ReportSummaryVO(0, 0, 0, 0);
        }
        return new ReportSummaryVO(
                row.getPending() == null ? 0L : row.getPending(),
                row.getProcessing() == null ? 0L : row.getProcessing(),
                row.getResolvedToday() == null ? 0L : row.getResolvedToday(),
                row.getTotalReports() == null ? 0L : row.getTotalReports()
        );
    }

    /**
     * 聚合状态用最小优先级还原：有任意一条待受理就显示待受理。
     */
    private ReportStatus statusFromRank(Integer rank) {
        ReportStatus[] statuses = ReportStatus.values();
        if (rank == null || rank < 0 || rank >= statuses.length) {
            return ReportStatus.PENDING;
        }
        return statuses[rank];
    }

    /**
     * 把 GROUP_CONCAT 的类型代码转成中文展示名，按枚举顺序去重。
     */
    private List<String> typeLabels(String joined) {
        if (joined == null || joined.isBlank()) {
            return List.of();
        }
        Set<String> labels = new LinkedHashSet<>();
        for (String code : Arrays.asList(joined.split(","))) {
            if (!code.isBlank()) {
                labels.add(ReportType.from(code).label());
            }
        }
        return List.copyOf(labels);
    }

    @Override
    @Transactional
    public void resolve(ResolveReportRequest request, Long operatorId) {
        if (request == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "处置请求不能为空");
        }
        ReportTargetType target = ReportTargetType.from(request.targetType());
        ReportStatus status = ReportStatus.from(request.status());
        String targetId = normalizeTargetId(request.targetId(), target);
        int updated = reportMapper.updateStatusByTarget(
                target.name(), targetId, status.name(), operatorId);
        if (updated == 0) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "举报记录不存在");
        }
    }
}
