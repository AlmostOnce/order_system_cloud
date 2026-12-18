package com.hbue.ordering.user.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.role.RoleCode;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.user.client.AdminBroadcastNotificationClient;
import com.hbue.ordering.user.dto.request.AdminBroadcastRequest;
import com.hbue.ordering.user.mapper.UserMapper;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.service.AdminNotificationBroadcastService;
import com.hbue.ordering.user.vo.AdminBroadcastResultVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 系统管理员群发站内信实现。
 *
 * <p>收件人解析只查未注销账号：已匿名化账号不再收信，封禁账号仍会收到平台正式告知。
 * 按角色发送时不在这里做分页，而是一次取出编号后按 500 人分片调用通知服务；同一
 * 批次标识下的重复投递由通知服务的唯一键吸收，因此分片失败后可安全重试。</p>
 *
 * <p>调用通知服务失败时直接报错，不把部分成功伪装成全部成功；提示文案明确告诉
 * 管理员可以用同一批次重试，避免重复建批次造成真正的重复群发。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@Service
public class AdminNotificationBroadcastServiceImpl
        extends ServiceImpl<UserMapper, UserDO>
        implements AdminNotificationBroadcastService {

    /** 当前类日志对象。 */
    private static final Logger log = LoggerFactory.getLogger(AdminNotificationBroadcastServiceImpl.class);

    /** 单次请求最多指定的账号数，与账号页勾选上限保持一致。 */
    private static final int MAX_EXPLICIT_UUIDS = 200;

    /** 单次内部调用的收件人上限，与通知服务一致。 */
    private static final int BATCH_SIZE = 500;

    /** 批次标识格式，可由前端 crypto.randomUUID 或同等标识生成。 */
    private static final String BATCH_PATTERN = "[A-Za-z0-9_-]{8,64}";

    /** 标题与正文上限，与通知表列宽一致。 */
    private static final int MAX_TITLE_LENGTH = 120;

    /** 正文上限，与通知表列宽一致。 */
    private static final int MAX_CONTENT_LENGTH = 500;

    /** 账号数据访问，用于解析收件人。 */
    private final UserMapper userMapper;

    /** 通知服务群发客户端。 */
    private final AdminBroadcastNotificationClient notificationClient;

    /** 服务间共享密钥。 */
    private final String internalToken;

    /**
     * 创建群发站内信业务实现。
     *
     * @param userMapper         账号数据访问
     * @param notificationClient 通知服务群发客户端
     * @param internalToken      服务间共享密钥
     */
    public AdminNotificationBroadcastServiceImpl(
            UserMapper userMapper,
            AdminBroadcastNotificationClient notificationClient,
            @Value("${internal.scope.token:}") String internalToken
    ) {
        this.userMapper = userMapper;
        this.notificationClient = notificationClient;
        this.internalToken = internalToken;
    }

    /**
     * 按角色或指定账号群发站内信。
     *
     * @param request 管理端请求
     * @return 收件人数与投递统计
     */
    @Override
    public AdminBroadcastResultVO broadcast(AdminBroadcastRequest request) {
        if (request == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "群发请求不能为空");
        }
        String batchId = request.batchId() == null ? "" : request.batchId().trim();
        if (!batchId.matches(BATCH_PATTERN)) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "群发批次标识不合法");
        }
        String title = normalizeText(request.title(), MAX_TITLE_LENGTH, "通知标题");
        String content = normalizeText(request.content(), MAX_CONTENT_LENGTH, "通知正文");

        List<Long> recipients = resolveRecipients(request.roleCode(), request.userUuids());
        if (recipients.isEmpty()) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "没有符合条件的收件人");
        }

        int delivered = 0;
        int duplicates = 0;
        for (int start = 0; start < recipients.size(); start += BATCH_SIZE) {
            int end = Math.min(start + BATCH_SIZE, recipients.size());
            Map<String, Object> body = Map.of(
                    "batchId", batchId,
                    "recipientIds", new ArrayList<>(recipients.subList(start, end)),
                    "title", title,
                    "content", content
            );
            ApiResponse<Map<String, Object>> response;
            try {
                response = notificationClient.broadcast(internalToken, body);
            } catch (RuntimeException exception) {
                log.error("群发站内信调用通知服务失败，batchId={} from={} to={}",
                        batchId, start, end - 1, exception);
                throw new BusinessException(
                        CommonErrorCode.SERVICE_UNAVAILABLE,
                        "通知服务暂时不可用；已投递的收件人可用同一批次重试，不会重复发送"
                );
            }
            if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
                throw new BusinessException(
                        CommonErrorCode.SERVICE_UNAVAILABLE,
                        "群发未全部完成；已投递的收件人可用同一批次重试，不会重复发送"
                );
            }
            Map<String, Object> data = response.getData();
            if (data != null) {
                delivered += intValue(data.get("delivered"));
                duplicates += intValue(data.get("duplicates"));
            }
        }
        return new AdminBroadcastResultVO(recipients.size(), delivered, duplicates);
    }

    /**
     * 按角色或指定账号解析未注销收件人编号，保持去重后的首次出现顺序。
     */
    private List<Long> resolveRecipients(String roleCode, List<String> userUuids) {
        boolean hasRole = roleCode != null && !roleCode.isBlank();
        boolean hasUsers = userUuids != null && !userUuids.isEmpty();
        if (hasRole == hasUsers) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "收件人必须且只能选择「按角色」或「指定账号」中的一种"
            );
        }
        Set<Long> recipients = new LinkedHashSet<>();
        if (hasRole) {
            RoleCode role = RoleCode.findByCode(roleCode.trim());
            if (role == null) {
                throw new BusinessException(CommonErrorCode.BAD_REQUEST, "角色编码不合法");
            }
            List<Long> ids = userMapper.selectActiveIdsByRole(role.getCode());
            if (ids != null) {
                for (Long id : ids) {
                    if (id != null && id > 0) {
                        recipients.add(id);
                    }
                }
            }
            return new ArrayList<>(recipients);
        }

        List<String> distinct = distinctUuids(userUuids);
        if (distinct.size() > MAX_EXPLICIT_UUIDS) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "单次最多选择 " + MAX_EXPLICIT_UUIDS + " 个账号"
            );
        }
        List<UserDO> rows = userMapper.selectAdminDirectoryByUuids(distinct);
        if (rows != null) {
            for (UserDO row : rows) {
                if (row != null && row.getUserId() != null) {
                    recipients.add(row.getUserId());
                }
            }
        }
        return new ArrayList<>(recipients);
    }

    /**
     * 去掉空白与重复账号标识，保持首次出现顺序。
     */
    private List<String> distinctUuids(List<String> userUuids) {
        Set<String> unique = new LinkedHashSet<>();
        for (String value : userUuids) {
            if (value == null) {
                continue;
            }
            String trimmed = value.trim();
            if (!trimmed.isEmpty() && trimmed.length() <= 64) {
                unique.add(trimmed);
            }
        }
        return new ArrayList<>(unique);
    }

    /**
     * 校验并规范化通知文本：空白直接拒绝，超长也拒绝而不是静默截断。
     */
    private String normalizeText(String value, int maxLength, String label) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isEmpty()) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, label + "不能为空");
        }
        if (normalized.length() > maxLength) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    label + "不能超过 " + maxLength + " 个字符"
            );
        }
        return normalized;
    }

    /**
     * 通知服务返回的计数字段兼容 Integer / Long。
     */
    private int intValue(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }
}
