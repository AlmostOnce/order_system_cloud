package com.hbue.ordering.user.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.Audited;
import com.hbue.ordering.user.model.NicknameBlacklistDO;
import com.hbue.ordering.user.service.impl.NicknameBlacklistService;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 昵称黑名单管理接口（违规昵称处置方案 §5.3，仅系统管理员）。
 *
 * <p>独立前缀 {@code /moderation/}：避免与 {@code /users/{userUuid}} 的路径参数
 * 映射产生歧义，也让处置类接口在网关/文档里可按前缀整体识别。页面定位是
 * 「补录与纠正误收录」——核心场景（违规昵称改不回原名）靠处置时的自动收录
 * 即可运转，不依赖本页。</p>
 *
 * <p>词条写入统一由服务端按 {@code NicknameRules.normalize} 生成匹配键，
 * 接口只收原文；重复词条（含空格/全角变体）409，超长 400。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Validated
@RestController
@Tag(name = "昵称黑名单")
@RequestMapping("/moderation/nickname-blacklist")
@PreAuthorize("hasRole('SYSTEM_ADMIN')")
public class NicknameBlacklistAdministrationController {

    /**
     * 昵称黑名单服务。
     */
    private final NicknameBlacklistService blacklistService;

    /**
     * 创建昵称黑名单管理接口。
     *
     * @param blacklistService 昵称黑名单服务
     */
    public NicknameBlacklistAdministrationController(NicknameBlacklistService blacklistService) {
        this.blacklistService = blacklistService;
    }

    /**
     * 词条列表，支持关键词与启停过滤。
     *
     * @param keyword 关键词（按原文或匹配键模糊匹配），可空
     * @param enabled 启停过滤，可空表示不过滤
     * @return 词条列表，按录入时间倒序
     */
    @GetMapping
    public ApiResponse<List<NicknameBlacklistDO>> list(
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "enabled", required = false) Boolean enabled
    ) {
        return ApiResponse.success(blacklistService.list(keyword, enabled));
    }

    /**
     * 人工录入词条（source=MANUAL）。
     *
     * @param jwt  当前登录操作者 JWT
     * @param body 请求体：term 词条原文（必填）、note 备注（可空）
     * @return 新录入的词条
     */
    @PostMapping
    // 词库变更直接影响所有用户的昵称校验结果，必须能回答「谁在什么时候加了哪个词」。
    @Audited(action = "USER_BLACKLIST_ADD", targetType = "NICKNAME_BLACKLIST")
    public ApiResponse<NicknameBlacklistDO> add(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody AddTermRequest body
    ) {
        return ApiResponse.success(blacklistService.add(
                body == null ? null : body.term(),
                body == null ? null : body.note(),
                Long.valueOf(jwt.getSubject())
        ));
    }

    /**
     * 启停词条（误收录时停用，该词立即可用；已有昵称不受影响）。
     *
     * @param id   词条 ID
     * @param body 请求体：enabled 目标状态
     * @return 无数据的成功响应
     */
    @PatchMapping("/{id}")
    // 停用词条等于放开一个限制，属于放宽管控的动作，审计价值高于新增。
    @Audited(action = "USER_BLACKLIST_TOGGLE", targetType = "NICKNAME_BLACKLIST", targetId = "#id")
    public ApiResponse<Void> setEnabled(
            @PathVariable("id") Long id,
            @RequestBody SetEnabledRequest body
    ) {
        blacklistService.setEnabled(id, body != null && body.enabled());
        return ApiResponse.success(null);
    }

    /**
     * 物理删除词条。
     *
     * @param id 词条 ID
     * @return 无数据的成功响应
     */
    @DeleteMapping("/{id}")
    // 物理删除不可恢复：审计只记词条 ID 与操作结果，入参本身没有更多可追溯信息。
    @Audited(action = "USER_BLACKLIST_DELETE", targetType = "NICKNAME_BLACKLIST", targetId = "#id")
    public ApiResponse<Void> delete(@PathVariable("id") Long id) {
        blacklistService.delete(id);
        return ApiResponse.success(null);
    }

    /**
     * 录入词条请求体。
     *
     * @param term 词条原文
     * @param note 备注，可空
     */
    public record AddTermRequest(String term, String note) {
    }

    /**
     * 启停词条请求体。
     *
     * @param enabled 目标状态
     */
    public record SetEnabledRequest(boolean enabled) {
    }
}
