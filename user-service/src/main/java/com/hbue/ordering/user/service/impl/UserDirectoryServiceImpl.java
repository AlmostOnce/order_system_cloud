package com.hbue.ordering.user.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.role.RoleCode;
import com.hbue.ordering.common.core.scope.UserScopeSnapshot;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.client.WindowInternalClient;
import com.hbue.ordering.user.mapper.UserMapper;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.model.UserDailyNewCountDO;
import com.hbue.ordering.user.model.UserRoleStatusCountDO;
import com.hbue.ordering.user.service.UserDataScopeService;
import com.hbue.ordering.user.service.UserDirectoryService;
import com.hbue.ordering.user.vo.AdminUserDailyCountVO;
import com.hbue.ordering.user.vo.AdminUserDirectorySummaryVO;
import com.hbue.ordering.user.vo.AdminUserPageVO;
import com.hbue.ordering.user.vo.AdminUserRoleCountVO;
import com.hbue.ordering.user.vo.AdminUserSummaryVO;
import com.hbue.ordering.user.vo.UserAccountBriefVO;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 管理端账号检索业务实现。
 *
 * <p>只做读取与范围收敛，不修改角色、状态或数据范围。安全边界有三层：
 * 控制器上的 {@code @PreAuthorize} 限定角色；本实现按操作者的范围快照决定
 * 候选账号集合，绝不接受客户端传入的范围参数；响应只返回脱敏字段，不返回
 * 内部主键、密码哈希或完整邮箱。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 *
 * @author order-system
 * @date 2026-11-28
 */
@Service
public class UserDirectoryServiceImpl extends ServiceImpl<UserMapper, UserDO> implements UserDirectoryService {

    /**
     * 默认每页条数，与前端首屏请求保持一致。
     */
    private static final int DEFAULT_PAGE_SIZE = 20;

    /**
     * 单页最大条数，防止一次拉取过多账号。
     */
    private static final int MAX_PAGE_SIZE = 50;

    /**
     * 单次导出的最大账号数。
     *
     * <p>与审计导出同一思路：上限由服务端固定，超出返回 409 让管理员缩小筛选条件，
     * 不截断成一份看似完整的文件。5000 行足以覆盖当前学期规模。</p>
     */
    private static final int EXPORT_LIMIT = 5000;

    /**
     * 单次批量账号摘要的最大数量。
     *
     * <p>黑名单页一页最多 50 条，每次只补全当前页涉及的上传者与操作者；100 的上限
     * 既覆盖两个 ID 字段的并集，也挡住调用方把它当成全量账号导出通道。</p>
     */
    private static final int BRIEF_MAX_IDS = 100;

    /**
     * 合法游标格式：正整数，长度不足以溢出 long。
     */
    private static final String CURSOR_PATTERN = "[1-9][0-9]{0,18}";

    /**
     * 账号状态：启用。
     */
    private static final Integer STATUS_ENABLED = 1;

    /**
     * 账号状态：禁用。
     */
    private static final Integer STATUS_DISABLED = 0;

    /**
     * 可以持有数据范围的业务角色。
     *
     * <p>数据范围只对需要经营餐厅或档口的角色有意义：顾客没有业务数据，
     * 系统管理员按职责分离不接触业务范围。候选检索与写入校验共用同一集合，
     * 避免前端过滤与后端授权规则分叉。</p>
     */
    private static final List<String> SCOPE_TARGET_ROLE_CODES = List.of(
            RoleCode.STALL_MANAGER.getCode(),
            RoleCode.RESTAURANT_MANAGER.getCode(),
            RoleCode.GENERAL_MANAGER.getCode()
    );

    /**
     * 账号汇总的角色展示顺序：管理角色在前，顾客在后。
     *
     * <p>与前端账号页筛选顺序保持一致；未知或历史角色追加在末尾，既不隐藏
     * 账号，也不打乱固定角色在环图中的颜色顺序。</p>
     */
    private static final List<String> SUMMARY_ROLE_ORDER = List.of(
            RoleCode.SYSTEM_ADMIN.getCode(),
            RoleCode.GENERAL_MANAGER.getCode(),
            RoleCode.RESTAURANT_MANAGER.getCode(),
            RoleCode.STALL_MANAGER.getCode(),
            RoleCode.CUSTOMER.getCode()
    );

    /**
     * 每日新增统计覆盖的天数，含当天。
     */
    private static final int SUMMARY_DAYS = 7;

    /**
     * 账号数据访问接口。
     */
    private final UserMapper userMapper;

    /**
     * 用户数据范围业务服务，用于读取操作者的范围快照。
     */
    private final UserDataScopeService userDataScopeService;

    /**
     * 档口与餐厅内部查询客户端，用于把餐厅范围展开成档口集合。
     */
    private final WindowInternalClient windowInternalClient;

    /**
     * 服务间共享密钥。
     */
    private final String internalScopeToken;

    /**
     * 创建管理端账号检索业务实现。
     *
     * @param userMapper           账号数据访问接口
     * @param userDataScopeService 用户数据范围业务服务
     * @param windowInternalClient 档口与餐厅内部查询客户端
     * @param internalScopeToken   服务间共享密钥
     */
    public UserDirectoryServiceImpl(
            UserMapper userMapper,
            UserDataScopeService userDataScopeService,
            WindowInternalClient windowInternalClient,
            @Value("${internal.scope.token:}") String internalScopeToken
    ) {
        this.userMapper = userMapper;
        this.userDataScopeService = userDataScopeService;
        this.windowInternalClient = windowInternalClient;
        this.internalScopeToken = internalScopeToken;
    }

    /**
     * 系统管理员检索账号目录。
     *
     * @param operatorId 操作者用户 ID
     * @param keyword    关键词，可为空
     * @param userUuid   账号对外标识精确筛选，可为空
     * @param roleCode   角色编码筛选，可为空
     * @param status     状态筛选：1 启用、0 禁用，可为空
     * @param cursor     上一页游标，首屏为空
     * @param size       每页条数
     * @return 游标分页的账号摘要
     */
    @Override
    public AdminUserPageVO listDirectory(
            Long operatorId,
            String keyword,
            String userUuid,
            String roleCode,
            Integer status,
            String cursor,
            int size
    ) {
        requireOperator(operatorId);
        String normalizedRole = normalizeRoleCode(roleCode);
        requireValidStatus(status);
        Long beforeId = parseCursor(cursor);
        int limit = normalizePageSize(size);

        String trimmedKeyword = trimToNull(keyword);
        List<UserDO> rows = userMapper.selectAdminDirectoryPage(
                likePattern(trimmedKeyword),
                trimmedKeyword,
                normalizeUserUuid(userUuid),
                normalizedRole,
                status,
                beforeId,
                limit + 1
        );
        return toPage(rows, limit);
    }

    /**
     * 导出系统管理员可见的账号目录。
     *
     * <p>复用列表查询的过滤条件与脱敏转换，保证「页面上看到什么，导出就是什么」。
     * 查询时多取一条用于判断是否超过上限，超过时直接 409，不返回半份文件。</p>
     *
     * @param operatorId 操作者用户 ID
     * @param keyword    关键词，可为空
     * @param userUuid   账号对外标识精确筛选，可为空
     * @param roleCode   角色编码筛选，可为空
     * @param status     状态筛选：1 启用、0 禁用，可为空
     * @return 脱敏账号摘要
     */
    @Override
    public List<AdminUserSummaryVO> exportDirectory(
            Long operatorId,
            String keyword,
            String userUuid,
            String roleCode,
            Integer status
    ) {
        requireOperator(operatorId);
        String normalizedRole = normalizeRoleCode(roleCode);
        requireValidStatus(status);
        String trimmedKeyword = trimToNull(keyword);

        List<UserDO> rows = userMapper.selectAdminDirectoryPage(
                likePattern(trimmedKeyword),
                trimmedKeyword,
                normalizeUserUuid(userUuid),
                normalizedRole,
                status,
                null,
                EXPORT_LIMIT + 1
        );
        // 多取的一条命中说明结果超过上限；此时整份导出失败，避免截断造成误判。
        if (rows.size() > EXPORT_LIMIT) {
            throw new BusinessException(
                    CommonErrorCode.CONFLICT,
                    "导出范围超过 " + EXPORT_LIMIT + " 条，请缩小筛选条件"
            );
        }
        List<AdminUserSummaryVO> items = new ArrayList<>(rows.size());
        for (UserDO row : rows) {
            items.add(toSummary(row));
        }
        return items;
    }

    /**
     * 按勾选账号导出账号信息。
     *
     * <p>先按勾选顺序去重，再限制条数并批量读取，最后按原顺序重排：勾选集合可能
     * 包含重复项（例如重复点击），也可能混入页面停留期间被注销的账号。重复直接合并，
     * 账号缺失则整份导出失败——静默少行会让管理员以为文件覆盖了全部勾选账号。</p>
     *
     * @param operatorId 操作者用户 ID
     * @param userUuids  勾选账号的对外标识
     * @return 按勾选顺序排列的脱敏账号摘要
     */
    @Override
    public List<AdminUserSummaryVO> exportSelectedAccounts(
            Long operatorId,
            List<String> userUuids
    ) {
        requireOperator(operatorId);
        List<String> orderedUuids = distinctUuids(userUuids);
        if (orderedUuids.isEmpty()) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "请选择要导出的账号");
        }
        if (orderedUuids.size() > EXPORT_LIMIT) {
            throw new BusinessException(
                    CommonErrorCode.CONFLICT,
                    "导出范围超过 " + EXPORT_LIMIT + " 个账号，请减少选择"
            );
        }

        List<UserDO> rows = userMapper.selectAdminDirectoryByUuids(orderedUuids);
        Map<String, UserDO> byUuid = new HashMap<>();
        for (UserDO row : rows) {
            byUuid.put(row.getUserUuid(), row);
        }
        // 勾选后账号可能被注销或并发删除；数量对不上就整体拒绝，避免导出缺行。
        if (byUuid.size() != orderedUuids.size()) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "部分所选账号不存在或已注销，请刷新后重试"
            );
        }

        List<AdminUserSummaryVO> items = new ArrayList<>(orderedUuids.size());
        for (String uuid : orderedUuids) {
            items.add(toSummary(byUuid.get(uuid)));
        }
        return items;
    }

    /**
     * 按首次出现顺序去重账号标识，忽略空白项。
     *
     * <p>列表导出需要保持管理员在页面上的勾选顺序，因此使用 {@link LinkedHashSet}
     * 而不是普通 Set；空白项来自请求体伪造或前端异常，直接丢弃不参与后续查询。</p>
     *
     * @param userUuids 原始标识列表，可为 null
     * @return 去重后的标识列表，保持首次出现顺序
     */
    private List<String> distinctUuids(List<String> userUuids) {
        if (userUuids == null || userUuids.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String uuid : userUuids) {
            if (uuid != null && !uuid.isBlank()) {
                unique.add(uuid.trim());
            }
        }
        return new ArrayList<>(unique);
    }

    /**
     * 业务角色检索可授予范围的候选账号。
     *
     * <p>持有全平台范围的总经理检索全平台账号；餐厅经理只检索已持有本餐厅或
     * 其下属档口范围的账号。餐厅范围会先经 product-service 展开为档口集合，
     * 这样仅持有档口范围的档口负责人也能被经理检索到。两条路径都只返回
     * 档口负责人、餐厅经理、总经理，顾客与系统管理员不会成为范围授予目标。</p>
     *
     * @param operatorId 操作者用户 ID
     * @param keyword    关键词，可为空
     * @param cursor     上一页游标，首屏为空
     * @param size       每页条数
     * @return 游标分页的候选账号摘要
     */
    @Override
    public AdminUserPageVO listScopeCandidates(
            Long operatorId,
            String keyword,
            String cursor,
            int size
    ) {
        requireOperator(operatorId);
        Long beforeId = parseCursor(cursor);
        int limit = normalizePageSize(size);
        String trimmedKeyword = trimToNull(keyword);
        String pattern = likePattern(trimmedKeyword);

        UserScopeSnapshot operatorScopes =
                userDataScopeService.loadSnapshot(operatorId);

        // 全平台范围：可检索全平台账号，但仍只保留可持有数据范围的业务角色。
        if (operatorScopes.isPlatformScope()) {
            List<UserDO> rows = userMapper.selectScopeCandidatePage(
                    SCOPE_TARGET_ROLE_CODES,
                    pattern,
                    trimmedKeyword,
                    beforeId,
                    limit + 1
            );
            return toPage(rows, limit);
        }

        Set<Long> restaurantIds = new LinkedHashSet<>(
                operatorScopes.getRestaurantIds()
        );
        Set<Long> windowIds = new LinkedHashSet<>(
                operatorScopes.getWindowIds()
        );
        // 餐厅范围需要展开到档口：档口负责人通常只持有 WINDOW 范围。
        if (!restaurantIds.isEmpty()) {
            windowIds.addAll(resolveRestaurantWindowIds(
                    new ArrayList<>(restaurantIds)
            ));
        }
        // 没有任何餐厅或档口范围的经理不存在可授予对象，直接返回空页。
        if (restaurantIds.isEmpty() && windowIds.isEmpty()) {
            return new AdminUserPageVO(List.of(), null, false);
        }

        List<UserDO> rows = userMapper.selectScopedUserCandidates(
                SCOPE_TARGET_ROLE_CODES,
                new ArrayList<>(restaurantIds),
                new ArrayList<>(windowIds),
                pattern,
                trimmedKeyword,
                beforeId,
                limit + 1
        );
        return toPage(rows, limit);
    }

    /**
     * 汇总系统管理员可见的全部账号。
     *
     * <p>实现只做两件事：读取按角色与状态分组的计数、读取近 7 日按天分组的新增
     * 计数，其余口径在内存中累加。这样账号量增长时只增加数据库扫描量，不增加
     * 响应体大小，也不会像前端逐页拉取那样在账号超过上限后失真。</p>
     *
     * <p>统计口径为未软删除账号；已注销并完成匿名化的账号不会计入。近 7 日新增
     * 使用数据库日期分组，与账号创建时间同源，避免应用服务器时区不同导致跨日
     * 归属错误。没有新增的日期补 0 返回，前端不需要自行补点。</p>
     *
     * @param operatorId 操作者用户 ID
     * @return 账号目录汇总
     */
    @Override
    public AdminUserDirectorySummaryVO summarizeDirectory(Long operatorId) {
        requireOperator(operatorId);

        // 一次分组查询拿到所有角色与状态的组合，再在内存中累加五个口径。
        List<UserRoleStatusCountDO> rows = userMapper.countDirectoryByRoleAndStatus();
        long total = 0;
        long active = 0;
        long banned = 0;
        long customer = 0;
        // 未知或空角色统一归入 UNKNOWN，保证响应里的 roleCode 始终是可映射的字符串。
        Map<String, Long> countsByRole = new LinkedHashMap<>();
        for (UserRoleStatusCountDO row : rows) {
            long count = row.getTotal() == null ? 0 : row.getTotal();
            total += count;
            if (STATUS_ENABLED.equals(row.getStatus())) {
                active += count;
            } else if (STATUS_DISABLED.equals(row.getStatus())) {
                banned += count;
            }
            String roleCode = row.getRoleCode() == null
                    ? "UNKNOWN"
                    : row.getRoleCode();
            if (RoleCode.CUSTOMER.getCode().equals(roleCode)) {
                customer += count;
            }
            countsByRole.merge(roleCode, count, Long::sum);
        }

        // 固定角色按管理端展示顺序输出，未知角色追加在末尾，计数为 0 的角色不占位。
        List<AdminUserRoleCountVO> byRole = new ArrayList<>();
        for (String roleCode : SUMMARY_ROLE_ORDER) {
            Long count = countsByRole.remove(roleCode);
            if (count != null && count > 0) {
                byRole.add(new AdminUserRoleCountVO(roleCode, count));
            }
        }
        for (Map.Entry<String, Long> entry : countsByRole.entrySet()) {
            if (entry.getValue() != null && entry.getValue() > 0) {
                byRole.add(new AdminUserRoleCountVO(entry.getKey(), entry.getValue()));
            }
        }

        LocalDate today = LocalDate.now();
        LocalDate start = today.minusDays(SUMMARY_DAYS - 1L);
        Map<String, Long> dailyCounts = new HashMap<>();
        for (UserDailyNewCountDO row : userMapper.countDailyNewSince(start.atStartOfDay())) {
            if (row.getDay() != null) {
                dailyCounts.put(row.getDay(), row.getTotal() == null ? 0 : row.getTotal());
            }
        }

        long[] newCounts = new long[SUMMARY_DAYS];
        List<AdminUserDailyCountVO> dailyNew = new ArrayList<>(SUMMARY_DAYS);
        for (int index = 0; index < SUMMARY_DAYS; index += 1) {
            String date = start.plusDays(index).toString();
            long count = dailyCounts.getOrDefault(date, 0L);
            newCounts[index] = count;
            dailyNew.add(new AdminUserDailyCountVO(date, count));
        }

        // 每天结束时的累计账号数 = 当前总数 - 之后几天的新增数。
        // 未软删除账号的 createdAt 必然存在，因此该等式在统计口径内是精确的。
        long[] cumulative = new long[SUMMARY_DAYS];
        cumulative[SUMMARY_DAYS - 1] = total;
        for (int index = SUMMARY_DAYS - 2; index >= 0; index -= 1) {
            cumulative[index] = cumulative[index + 1] - newCounts[index + 1];
        }
        List<Long> dailyTotal = new ArrayList<>(SUMMARY_DAYS);
        for (long count : cumulative) {
            // 历史数据缺少创建时间等异常情况下也不返回负数，避免折线图失真。
            dailyTotal.add(Math.max(count, 0L));
        }

        return new AdminUserDirectorySummaryVO(
                total,
                active,
                banned,
                total - customer,
                List.copyOf(byRole),
                List.copyOf(dailyNew),
                List.copyOf(dailyTotal)
        );
    }

    /**
     * {@inheritDoc}
     *
     * <p>先按调用方顺序去重，再去掉空值与非法 ID，最后批量查询。结果不保证顺序，
     * 调用方用 {@code userId} 建映射即可。已注销账号同样返回，并带 {@code deleted}
     * 标记，让管理端能显示「账号已注销」而不是留一个无法解释的 ID。</p>
     */
    @Override
    public List<UserAccountBriefVO> briefAccounts(Long operatorId, List<Long> ids) {
        requireOperator(operatorId);

        // 去重并丢弃空值和非法 ID；保留首次出现顺序，方便调用方排查。
        Set<Long> orderedIds = new LinkedHashSet<>();
        if (ids != null) {
            for (Long id : ids) {
                if (id == null || id <= 0L) {
                    continue;
                }
                orderedIds.add(id);
            }
        }
        if (orderedIds.isEmpty()) {
            return List.of();
        }
        if (orderedIds.size() > BRIEF_MAX_IDS) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "单次最多查询 " + BRIEF_MAX_IDS + " 个账号"
            );
        }

        List<UserDO> rows = userMapper.selectBriefsByIds(new ArrayList<>(orderedIds));
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<UserAccountBriefVO> items = new ArrayList<>(rows.size());
        for (UserDO row : rows) {
            items.add(new UserAccountBriefVO(
                    row.getUserId(),
                    row.getUserUuid(),
                    row.getUserNo(),
                    row.getUsername(),
                    row.getRoleCode(),
                    row.getStatus(),
                    row.getDeletedAt() != null
            ));
        }
        return items;
    }

    /**
     * 通过 product-service 把餐厅集合展开为档口集合。
     *
     * @param restaurantIds 餐厅 ID 列表，保证非空
     * @return 档口 ID 列表；餐厅下暂无档口时返回空列表
     */
    private List<Long> resolveRestaurantWindowIds(List<Long> restaurantIds) {
        ApiResponse<List<Long>> response =
                windowInternalClient.getWindowIdsByRestaurants(
                        restaurantIds,
                        internalScopeToken
                );
        if (response == null
                || !CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
            // 范围展开依赖商品服务，远程失败时失败关闭，不返回可能越权的候选。
            throw new BusinessException(
                    CommonErrorCode.SERVICE_UNAVAILABLE,
                    "商品服务暂时不可用"
            );
        }
        List<Long> data = response.getData();
        return data == null ? List.of() : data;
    }

    /**
     * 校验操作者身份存在。
     *
     * @param operatorId 操作者用户 ID
     */
    private void requireOperator(Long operatorId) {
        if (operatorId == null) {
            throw new BusinessException(
                    CommonErrorCode.UNAUTHORIZED,
                    "未登录或登录已过期"
            );
        }
    }

    /**
     * 规范化并校验角色编码。
     *
     * @param roleCode 角色编码，可为空
     * @return 去空格后的合法角色编码；空输入返回 null 表示不限角色
     */
    private String normalizeRoleCode(String roleCode) {
        String normalized = trimToNull(roleCode);
        if (normalized == null) {
            return null;
        }
        if (RoleCode.findByCode(normalized) == null) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "角色编码不合法：" + normalized
            );
        }
        return normalized;
    }

    /**
     * 校验账号状态取值。
     *
     * @param status 状态值，可为空
     */
    private void requireValidStatus(Integer status) {
        if (status == null) {
            return;
        }
        if (!STATUS_ENABLED.equals(status) && !STATUS_DISABLED.equals(status)) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "账号状态只能是 0（禁用）或 1（启用）"
            );
        }
    }

    /**
     * 解析游标为内部主键。
     *
     * @param cursor 上一页返回的 nextCursor
     * @return 游标主键；首屏为空时返回 null
     */
    private Long parseCursor(String cursor) {
        String normalized = trimToNull(cursor);
        if (normalized == null) {
            return null;
        }
        if (!normalized.matches(CURSOR_PATTERN)) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "用户游标无效"
            );
        }
        return Long.valueOf(normalized);
    }

    /**
     * 规范化每页条数。
     *
     * @param size 请求条数
     * @return 落在允许区间内的条数
     */
    private int normalizePageSize(int size) {
        if (size <= 0) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(size, MAX_PAGE_SIZE);
    }

    /**
     * 把关键词转换为 LIKE 匹配串。
     *
     * <p>先转义转义符本身，再转义 {@code %} 与 {@code _}，防止用户输入被当作
     * 通配符扩大检索范围；SQL 中使用 {@code ESCAPE '!'} 声明转义符。</p>
     *
     * @param keyword 已去空格的关键词，可为 null
     * @return 形如 %keyword% 的匹配串；关键词为空时返回 null
     */
    private String likePattern(String keyword) {
        if (keyword == null) {
            return null;
        }
        String escaped = keyword
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
        return "%" + escaped + "%";
    }

    /**
     * 规范化账号对外标识的精确筛选条件。
     *
     * <p>该条件来自其它管理页带入的深链接参数，不参与模糊检索。长度上限只用于
     * 挡住异常长的输入，避免把参数当作任意检索串；真正的账号存在性由查询结果决定，
     * 找不到时返回空页而不是报错——被举报账号可能已经注销。</p>
     *
     * @param value 原始标识，可为空
     * @return 去空格后的标识；空输入返回 null 表示不限
     */
    private String normalizeUserUuid(String value) {
        String normalized = trimToNull(value);
        if (normalized == null) {
            return null;
        }
        if (normalized.length() > 64) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "账号标识不合法");
        }
        return normalized;
    }

    /**
     * 去掉首尾空白，空串转为 null。
     *
     * @param value 原始字符串
     * @return 去空格后的字符串或 null
     */
    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 将数据库记录转换为分页结果。
     *
     * <p>查询时已多取一条用于判断是否还有下一页；对外只返回请求条数，
     * 游标取当前页末条的内部主键。</p>
     *
     * @param rows  数据库返回的记录，最多 limit + 1 条
     * @param limit 请求条数
     * @return 游标分页结果
     */
    private AdminUserPageVO toPage(List<UserDO> rows, int limit) {
        if (rows == null || rows.isEmpty()) {
            return new AdminUserPageVO(List.of(), null, false);
        }
        boolean hasMore = rows.size() > limit;
        List<UserDO> visible = hasMore ? rows.subList(0, limit) : rows;
        List<AdminUserSummaryVO> items = new ArrayList<>(visible.size());
        for (UserDO row : visible) {
            items.add(toSummary(row));
        }
        String nextCursor = hasMore
                ? String.valueOf(visible.get(visible.size() - 1).getUserId())
                : null;
        return new AdminUserPageVO(items, nextCursor, hasMore);
    }

    /**
     * 将数据库记录转换为脱敏摘要。
     *
     * @param user 用户持久化对象
     * @return 账号摘要
     */
    private AdminUserSummaryVO toSummary(UserDO user) {
        return new AdminUserSummaryVO(
                user.getUserUuid(),
                user.getUserNo(),
                user.getUsername(),
                user.getRoleCode(),
                user.getStatus(),
                user.getBannedUntil(),
                user.getDeletionEffectiveAt(),
                maskEmail(user.getEmail()),
                user.getEmailVerifiedAt() != null,
                user.getCreatedAt()
        );
    }

    /**
     * 对邮箱做脱敏处理。
     *
     * <p>保留邮箱域名以帮助管理员区分账号来源，本地部分最多保留前两个字符。
     * 邮箱为空（历史账号或已注销）时返回 null，不做任何伪造。</p>
     *
     * @param email 完整邮箱
     * @return 形如 ab***@example.com 的脱敏邮箱；无法解析时返回 ***
     */
    private String maskEmail(String email) {
        if (email == null || email.isBlank()) {
            return null;
        }
        int at = email.indexOf('@');
        if (at <= 0) {
            return "***";
        }
        String local = email.substring(0, at);
        String domain = email.substring(at);
        String visible = local.length() <= 2
                ? local.substring(0, 1)
                : local.substring(0, 2);
        return visible + "***" + domain;
    }
}
