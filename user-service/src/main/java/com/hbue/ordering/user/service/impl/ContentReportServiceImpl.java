package com.hbue.ordering.user.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.scope.UserScopeSnapshot;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.user.client.AdminReportNotificationClient;
import com.hbue.ordering.user.client.CommentAuthorClient;
import com.hbue.ordering.user.client.CommentSourceClient;
import com.hbue.ordering.user.client.vo.CommentHideRequest;
import com.hbue.ordering.user.dto.request.ResolveReportRequest;
import com.hbue.ordering.user.dto.request.SubmitReportRequest;
import com.hbue.ordering.user.mapper.ContentReportMapper;
import com.hbue.ordering.user.mapper.UserMapper;
import com.hbue.ordering.user.model.ContentReportDO;
import com.hbue.ordering.user.model.ReportAggregateDO;
import com.hbue.ordering.user.model.ReportResolveAction;
import com.hbue.ordering.user.model.ReportStatus;
import com.hbue.ordering.user.model.ReportSummaryDO;
import com.hbue.ordering.user.model.ReportTargetSnapshot;
import com.hbue.ordering.user.model.ReportTargetType;
import com.hbue.ordering.user.model.ReportType;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.service.ContentReportService;
import com.hbue.ordering.user.service.ReportOperatorScope;
import com.hbue.ordering.user.service.UserDataScopeService;
import com.hbue.ordering.user.service.UserService;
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

    /**
     * 评论来源归属与隐藏客户端：提交时固化来源，受理时执行隐藏评论。
     */
    private final CommentSourceClient commentSourceClient;

    /**
     * 数据范围服务：经理类受理方的可见范围由它提供。
     */
    private final UserDataScopeService dataScopeService;

    /**
     * 用户业务服务：重置违规头像与昵称复用账号处置能力，避免重复实现处罚逻辑。
     */
    private final UserService userService;

    private final String internalToken;

    public ContentReportServiceImpl(ContentReportMapper reportMapper,
                                    UserMapper userMapper,
                                    AdminReportNotificationClient notificationClient,
                                    CommentAuthorClient commentAuthorClient,
                                    CommentSourceClient commentSourceClient,
                                    UserDataScopeService dataScopeService,
                                    UserService userService,
                                    @Value("${internal.scope.token:}") String internalToken) {
        this.reportMapper = reportMapper;
        this.userMapper = userMapper;
        this.notificationClient = notificationClient;
        this.commentAuthorClient = commentAuthorClient;
        this.commentSourceClient = commentSourceClient;
        this.dataScopeService = dataScopeService;
        this.userService = userService;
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
        // 评论类举报固化来源档口与餐厅：食堂经理据此按数据范围筛选与处置。
        // 反查失败不阻断举报，来源留空——这类记录只对系统管理员与总经理可见。
        ReportSource source = resolveReportSource(target, targetId);
        report.setSourceWindowId(source.windowId());
        report.setSourceRestaurantId(source.restaurantId());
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

    /**
     * 反查评论举报的来源归属。
     *
     * <p>只有评论类举报需要归属：头像与昵称举报不指向某个餐厅的档口，来源保持为空，
     * 因此不会进入食堂经理的可见范围。</p>
     *
     * <p>反查失败按未定位处理，不阻断举报受理——队列里仍有内容快照与作者信息，
     * 只是该条记录不向食堂经理开放。</p>
     *
     * @param target   举报对象类型
     * @param targetId 对象公开标识；评论类举报即讨论标识
     * @return 来源档口与餐厅；未定位时两者均为 null
     */
    private ReportSource resolveReportSource(ReportTargetType target, String targetId) {
        if (target != ReportTargetType.COMMENT) {
            return ReportSource.EMPTY;
        }
        try {
            ApiResponse<Map<String, Long>> response =
                    commentSourceClient.findSource(internalToken, targetId);
            if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                    || response.getData() == null) {
                return ReportSource.EMPTY;
            }
            Long windowId = response.getData().get("windowId");
            Long restaurantId = response.getData().get("restaurantId");
            if (windowId == null || restaurantId == null) {
                return ReportSource.EMPTY;
            }
            return new ReportSource(windowId, restaurantId);
        } catch (RuntimeException exception) {
            // 来源反查失败不影响举报受理：按来源留空保存，处置时由受理方按内容快照判断。
            log.warn("举报来源反查失败，按未定位保存 discussionId={}", targetId, exception);
            return ReportSource.EMPTY;
        }
    }

    /**
     * 来源归属：档口与餐厅。
     *
     * @param windowId     来源讨论所属档口 ID
     * @param restaurantId 来源档口所属餐厅 ID
     */
    private record ReportSource(Long windowId, Long restaurantId) {
        private static final ReportSource EMPTY = new ReportSource(null, null);
    }

    @Override
    public List<ReportItemVO> list(String status, String targetType, ReportOperatorScope scope) {
        String normalizedStatus = status == null || status.isBlank() ? null : status.trim().toUpperCase();
        String normalizedTargetType = targetType == null || targetType.isBlank()
                ? null : targetType.trim().toUpperCase();
        if (normalizedStatus != null) {
            ReportStatus.from(normalizedStatus);
        }
        if (normalizedTargetType != null) {
            ReportTargetType.from(normalizedTargetType);
        }

        ReportVisibility visibility = resolveVisibility(scope);
        if (visibility.isEmpty()) {
            // 受理方没有任何可见范围时直接返回空，不去拼没有意义的 IN 条件。
            return List.of();
        }
        List<ReportAggregateDO> rows = reportMapper.selectAggregates(
                normalizedStatus,
                normalizedTargetType,
                visibility.targetType(),
                visibility.restricted(),
                visibility.restaurantIds(),
                visibility.windowIds()
        );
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
    public ReportSummaryVO summary(ReportOperatorScope scope) {
        ReportVisibility visibility = resolveVisibility(scope);
        if (visibility.isEmpty()) {
            return new ReportSummaryVO(0, 0, 0, 0);
        }
        ReportSummaryDO row = reportMapper.selectSummary(
                visibility.targetType(),
                visibility.restricted(),
                visibility.restaurantIds(),
                visibility.windowIds()
        );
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
    public void resolve(ResolveReportRequest request, ReportOperatorScope scope) {
        if (request == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "处置请求不能为空");
        }
        ReportTargetType target = ReportTargetType.from(request.targetType());
        ReportStatus status = ReportStatus.from(request.status());
        String targetId = normalizeTargetId(request.targetId(), target);
        ReportOperatorScope operator = scope == null
                ? ReportOperatorScope.of(null, List.of())
                : scope;

        ReportTargetSnapshot snapshot = reportMapper.selectLatestTarget(target.name(), targetId);
        if (snapshot == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "举报记录不存在");
        }
        ReportVisibility visibility = resolveVisibility(operator);
        if (!visibility.covers(target, snapshot)) {
            // 越权要能与「记录不存在」区分开：受理方才能定位到授权配置问题，
            // 而不是以为数据丢了反复重试。
            throw new BusinessException(CommonErrorCode.FORBIDDEN, "没有处理该举报的权限");
        }

        // 处置动作先执行：动作失败抛异常回滚，状态保持原样，
        // 不会出现「显示已处置但内容仍然可见」的半状态。
        ReportResolveAction action = ReportResolveAction.parse(request.action());
        if (action != null) {
            applyAction(action, target, targetId, snapshot, operator);
        }

        int updated = reportMapper.updateStatusByTarget(
                target.name(), targetId, status.name(), operator.operatorId());
        if (updated == 0) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "举报记录不存在");
        }
    }

    /**
     * 执行一次内容处置动作。
     *
     * <p>动作与举报类型、受理角色严格对应：隐藏评论只针对评论类举报，
     * 重置头像与昵称属于账号级处置，只由系统管理员执行。</p>
     *
     * @param action   处置动作
     * @param target   举报对象类型
     * @param targetId 对象公开标识；评论类举报即讨论标识
     * @param snapshot 该对象最新一条举报快照
     * @param operator 受理方身份
     */
    private void applyAction(ReportResolveAction action, ReportTargetType target, String targetId,
                              ReportTargetSnapshot snapshot, ReportOperatorScope operator) {
        switch (action) {
            case HIDE_COMMENT -> {
                if (target != ReportTargetType.COMMENT) {
                    throw new BusinessException(CommonErrorCode.BAD_REQUEST, "只有评论类举报可以隐藏评论");
                }
                hideComment(targetId, snapshot, operator);
            }
            case RESET_AVATAR -> {
                requireSystemAdmin(operator, action);
                if (target != ReportTargetType.AVATAR) {
                    throw new BusinessException(CommonErrorCode.BAD_REQUEST, "只有头像类举报可以重置头像");
                }
                userService.resetUserAvatar(operator.operatorId(), resolveTargetUserId(snapshot));
            }
            case RESET_NICKNAME -> {
                requireSystemAdmin(operator, action);
                if (target != ReportTargetType.NICKNAME) {
                    throw new BusinessException(CommonErrorCode.BAD_REQUEST, "只有昵称类举报可以重置昵称");
                }
                userService.resetNickname(operator.operatorId(), resolveTargetUserId(snapshot));
            }
        }
    }

    /**
     * 隐藏被举报的评论。
     *
     * <p>调用评论服务内部接口执行，来源标注 {@code REPORT:<reportId>}，
     * 评论服务据此写自己的审计，事后可追溯「谁、因哪条举报、隐藏了哪条讨论」。</p>
     *
     * @param discussionId 讨论公开标识
     * @param snapshot     该对象最新一条举报快照
     * @param operator     受理方身份
     */
    private void hideComment(String discussionId, ReportTargetSnapshot snapshot,
                              ReportOperatorScope operator) {
        String source = "REPORT:" + snapshot.getReportId();
        ApiResponse<Void> response;
        try {
            response = commentSourceClient.hideDiscussion(
                    internalToken,
                    discussionId,
                    new CommentHideRequest(source, operator.operatorId()));
        } catch (RuntimeException exception) {
            log.warn("举报处置隐藏评论失败，discussionId={}, reportId={}",
                    discussionId, snapshot.getReportId(), exception);
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "隐藏评论失败，请稍后重试");
        }
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "隐藏评论失败，请稍后重试");
        }
        log.info("举报处置已隐藏评论，reportId={}, discussionId={}, operatorId={}",
                snapshot.getReportId(), discussionId, operator.operatorId());
    }

    /**
     * 解析被举报账号的内部编号。
     *
     * @param snapshot 该对象最新一条举报快照
     * @return 被举报账号内部编号
     */
    private Long resolveTargetUserId(ReportTargetSnapshot snapshot) {
        String uuid = snapshot.getTargetUserUuid();
        if (uuid == null || uuid.isBlank()) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "未能定位被举报账号，无法执行该处置");
        }
        return userService.resolvePublicUserId(uuid);
    }

    /**
     * 账号级处置只允许系统管理员执行。
     *
     * @param operator 受理方身份
     * @param action   本次动作
     */
    private void requireSystemAdmin(ReportOperatorScope operator, ReportResolveAction action) {
        if (!operator.hasSystemAdmin()) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN, action.label() + "只能由系统管理员执行");
        }
    }

    /**
     * 计算受理方的可见范围。
     *
     * <p>系统管理员受理全部类型与全部数据；总经理与食堂经理只受理评论类举报，
     * 可见范围由数据范围快照决定——持有全平台范围的经理可见全部评论类举报，
     * 只有餐厅或档口范围的经理只能看到落在范围内的举报；来源为空的记录
     * （历史数据或反查失败）不向食堂经理开放。</p>
     *
     * @param scope 受理方身份
     * @return 可见范围
     */
    private ReportVisibility resolveVisibility(ReportOperatorScope scope) {
        if (scope == null) {
            return ReportVisibility.all();
        }
        if (scope.hasSystemAdmin()) {
            return ReportVisibility.all();
        }
        if (!scope.hasGeneralManager() && !scope.hasRestaurantManager()) {
            // 其它角色没有举报受理权。
            return ReportVisibility.none();
        }
        UserScopeSnapshot snapshot = scope.operatorId() == null
                ? UserScopeSnapshot.empty(null)
                : dataScopeService.loadSnapshot(scope.operatorId());
        if (snapshot.isPlatformScope()) {
            return ReportVisibility.comments(false, null, null);
        }
        List<Long> restaurantIds = new ArrayList<>(snapshot.getRestaurantIds());
        List<Long> windowIds = new ArrayList<>(snapshot.getWindowIds());
        if (restaurantIds.isEmpty() && windowIds.isEmpty()) {
            return ReportVisibility.none();
        }
        return ReportVisibility.comments(
                true,
                restaurantIds.isEmpty() ? null : restaurantIds,
                windowIds.isEmpty() ? null : windowIds
        );
    }

    /**
     * 受理方的可见范围：类型限制加数据范围限制。
     *
     * @param targetType    可处理的类型限制，null 表示不限类型
     * @param restricted    是否按数据范围收敛
     * @param restaurantIds 可见餐厅编号，null 表示该维度不参与过滤
     * @param windowIds     可见档口编号，null 表示该维度不参与过滤
     */
    private record ReportVisibility(String targetType, boolean restricted,
                                    List<Long> restaurantIds, List<Long> windowIds) {

        /**
         * 不限类型与数据范围：系统管理员。
         *
         * @return 可见范围
         */
        static ReportVisibility all() {
            return new ReportVisibility(null, false, null, null);
        }

        /**
         * 看不到任何举报：没有受理角色，或没有任何数据范围。
         *
         * @return 可见范围
         */
        static ReportVisibility none() {
            return new ReportVisibility(ReportTargetType.COMMENT.name(), true, null, null);
        }

        /**
         * 只受理评论类举报，可选按餐厅或档口范围收敛。
         *
         * @param restricted    是否按数据范围收敛
         * @param restaurantIds 可见餐厅编号，可空
         * @param windowIds     可见档口编号，可空
         * @return 可见范围
         */
        static ReportVisibility comments(boolean restricted, List<Long> restaurantIds, List<Long> windowIds) {
            return new ReportVisibility(ReportTargetType.COMMENT.name(), restricted, restaurantIds, windowIds);
        }

        /**
         * 是否完全没有可见记录；为真时直接返回空结果，不再查库。
         *
         * @return 没有可见记录时返回 true
         */
        boolean isEmpty() {
            return restricted && restaurantIds == null && windowIds == null;
        }

        /**
         * 判断某个被举报对象是否落在可见范围内。
         *
         * <p>类型限制与数据范围限制都要成立：经理只能处置评论类举报，
         * 否则绕过列表直接构造请求就能处置头像或昵称举报。</p>
         *
         * @param target   举报对象类型
         * @param snapshot 该对象最新一条举报快照
         * @return 可见时返回 true
         */
        boolean covers(ReportTargetType target, ReportTargetSnapshot snapshot) {
            if (targetType != null && !targetType.equals(target.name())) {
                return false;
            }
            if (!restricted) {
                return true;
            }
            if (snapshot == null) {
                return false;
            }
            if (restaurantIds != null && snapshot.getSourceRestaurantId() != null
                    && restaurantIds.contains(snapshot.getSourceRestaurantId())) {
                return true;
            }
            return windowIds != null && snapshot.getSourceWindowId() != null
                    && windowIds.contains(snapshot.getSourceWindowId());
        }
    }
}
