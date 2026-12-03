package com.hbue.ordering.common.web.audit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记「该写接口已有 Service 层审计，兜底切面不要再记一条」。
 *
 * <p>{@link WriteAuditCoverageAspect} 为所有未被 {@link Audited} 标注的写接口补审计，
 * 目的是消除覆盖盲区。但少数接口的审计发生在 Service 层：那里能拿到业务状态迁移的
 * 前后值、并发判定结果等控制器拿不到的信息，记录质量高于兜底切面。
 * 这时控制器方法标注本注解，避免同一个动作被记两次。</p>
 *
 * <p>本注解只影响兜底切面，不影响 {@link Audited} 与手工 {@code record} 调用。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface AuditCoverageExempt {
    /**
     * 豁免原因，便于后来的人判断这个豁免是否仍然成立。
     *
     * @return 已有审计的位置与动作码
     */
    String value() default "";
}
