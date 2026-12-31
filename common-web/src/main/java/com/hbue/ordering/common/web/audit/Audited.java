package com.hbue.ordering.common.web.audit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 管理操作的审计标记。
 *
 * <p>标注在 Controller 方法上即可获得审计：操作者身份、结果、错误码、请求标识、
 * IP 与 User-Agent 全部由 {@link AuditAspect} 采集，业务代码不写一行审计语句。</p>
 *
 * <p>只用于「管理侧写操作」。查询接口不标注——审计表按操作留痕，翻页查询会把表刷满
 * 且没有溯源价值；确有需要的（如导出）单独手写 {@link ManagementAuditLogger#record}。</p>
 *
 * <p>失败也会记录：越权尝试、参数校验不过、状态机拒绝推进，恰恰是排查内部风险时
 * 最需要的那部分痕迹。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Audited {

    /**
     * 操作动作编码，建议「领域_动作」全大写，例如 {@code ACCOUNT_STATUS_UPDATE}。
     *
     * <p>该值直接入库并参与筛选，改名会让历史记录与新记录分裂，确定后不要随意调整。</p>
     *
     * @return 动作编码
     */
    String action();

    /**
     * 目标类型，例如 {@code ACCOUNT}、{@code WINDOW}、{@code ORDER}。
     *
     * <p>以 {@code #} 开头时按 SpEL 求值，可用方法参数名，例如 {@code "#request.targetType"}；
     * 否则视为字面量。求值失败时置空，不影响业务。</p>
     *
     * @return 目标类型表达式或字面量
     */
    String targetType();

    /**
     * 目标标识。
     *
     * <p>以 {@code #} 开头时按 SpEL 求值，可用方法参数名，例如 {@code "#userUuid"}、
     * {@code "#request.windowId"}；否则视为字面量。求值失败时置空，不影响业务。</p>
     *
     * @return 目标标识表达式或字面量
     */
    String targetId() default "";

    /**
     * 变更前状态的 SpEL 表达式，可选。
     *
     * <p>注解采集只能看到方法入参，看不到数据库里的旧值；对「状态从 A 改成 B」这类
     * 动作，若调用方把旧值作为参数传入（如期望状态、当前状态），可用本属性把旧值写进
     * 审计的 {@code before_state}。以 {@code #} 开头按 SpEL 求值，否则视为字面量；
     * 求值失败时置空，不影响业务。</p>
     *
     * <p>默认空表示不记录变更前状态，此时 {@code before_state} 为空，审计页只展示
     * 动作结果与变更后快照。</p>
     *
     * @return 变更前状态的表达式或字面量
     */
    String before() default "";

    /**
     * 是否记录入参快照。
     *
     * <p>默认记录。含密码、令牌等字段的参数名会被自动脱敏；快照超长时截断。
     * 大文件上传一类的方法应关闭。</p>
     *
     * @return 需要记录入参快照时为 true
     */
    boolean snapshot() default true;

    /**
     * 只在这些角色操作时记录。
     *
     * <p>为空表示不限。评价修改一类接口学生本人也能调，若不加限制，审计表会被
     * 「用户改自己的评价」刷满，真正需要溯源的管理动作反而被淹没。</p>
     *
     * @return 需要记录的角色编码，不带 {@code ROLE_} 前缀
     */
    String[] roles() default {};
}
