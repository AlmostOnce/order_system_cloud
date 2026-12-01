package com.hbue.ordering.audit.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 插件配置。
 *
 * <p>缺了 {@link PaginationInnerInterceptor}，{@code selectPage} 不会报错，而是静默
 * 返回全表：分页 SQL 不拼 {@code LIMIT}，{@code total} 也不可信。这是本类存在的原因，
 * 也是验证清单里「请求 size=5 看返回条数」那一项要专门验的东西。</p>
 *
 * <p>单库单数据源，只需一个拦截器；审计查询没有逻辑删除与多租户，因此不加其余插件。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@Configuration(proxyBeanMethods = false)
public class MybatisPlusConfig {

    /**
     * 注册分页拦截器，方言固定为 MySQL。
     *
     * @return MyBatis-Plus 拦截器链
     */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        // 审计表只增不删，用不到逻辑删除插件；分页是唯一需要的内置能力。
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        return interceptor;
    }
}
