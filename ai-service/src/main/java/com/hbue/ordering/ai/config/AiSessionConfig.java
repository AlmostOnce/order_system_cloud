package com.hbue.ordering.ai.config;

import com.hbue.ordering.ai.config.AiProperties;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.jdbc.JdbcSessionRepository;
import org.springframework.ai.session.jdbc.JdbcSessionRepositoryDialect;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 会话记忆基础设施装配。
 *
 * <p>本类显式装配 Spring AI 2.1.0 的 Session 栈，而不是依赖 starter 的自动配置，原因
 * 有三点：</p>
 *
 * <ol>
 *   <li><b>建表归口</b>：会话表由项目的迁移脚本创建（ai_db/V3），自动配置若参与建表会
 *       绕过「迁移脚本 + SET NAMES utf8mb4」的既有约定；</li>
 *   <li><b>归属索引可控</b>：会话必须能按用户检索（列表与注销清理），这里显式声明
 *       {@code user_id} 为索引属性；</li>
 *   <li><b>TTL 与系统指令策略显式</b>：会话存活期来自业务配置，且系统指令不入会话
 *       （Prompt 每次从版本化表中读取注入），避免会话里残留过期指令。</li>
 * </ol>
 *
 * <p>会话库与业务库同为 {@code ai_db}，使用同一个数据源，因此会话事件写入与业务写入
 * 可以落在同一个本地事务里；这一点是「会话同步写入、展示消息异步投递」方案的前提。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Configuration
public class AiSessionConfig {

    /**
     * 创建会话持久化实现。
     *
     * <p>只提供数据源即可：方言由 {@link JdbcSessionRepositoryDialect#from(DataSource)}
     * 按数据源类型自动选择（本项目为 MySQL），事务管理器与 JsonMapper 在构建器内部有
     * 默认实现。索引属性必须包含用户归属字段，否则无法按用户查会话与清理其历史。</p>
     *
     * @param dataSource   ai_db 数据源
     * @param aiProperties 业务参数配置
     * @return 会话仓储
     */
    @Bean
    public JdbcSessionRepository aiJdbcSessionRepository(DataSource dataSource,
                                                         AiProperties aiProperties) {
        return JdbcSessionRepository.builder()
                .dataSource(dataSource)
                .dialect(JdbcSessionRepositoryDialect.from(dataSource))
                .indexedAttributes(Set.of(aiProperties.getMemory().getUserIdAttribute()))
                .build();
    }

    /**
     * 创建会话服务。
     *
     * <p>系统指令不入会话：{@code allowSystemMessages=false} 与「系统指令每次从
     * 版本化 Prompt 注入」一致，避免会话里存下可能已过期的指令正文。默认存活期取
     * 业务配置，保证与清理任务口径一致。</p>
     *
     * @param repository   会话仓储
     * @param aiProperties 业务参数配置
     * @return 会话服务
     */
    @Bean
    public SessionService aiSessionService(JdbcSessionRepository repository,
                                           AiProperties aiProperties) {
        return DefaultSessionService.builder()
                .sessionRepository(repository)
                .allowSystemMessages(false)
                .defaultTimeToLive(Duration.ofDays(aiProperties.getMemory().getSessionTtlDays()))
                .build();
    }

    /**
     * 创建会话压缩任务执行器。
     *
     * <p>压缩要在回答返回之后执行，不能占用用户请求的响应时间，因此放到独立线程池。
     * 线程数固定为 1：压缩要调用模型生成摘要，串行执行可以避免与用户请求争抢本地
     * 模型资源，也避免同一时刻产生多个摘要调用。</p>
     *
     * <p>队列满时按拒绝策略丢弃任务：压缩是尽力而为的维护动作，丢弃一次不影响
     * 对话，下一轮对话会再次触发压缩。</p>
     *
     * @param aiProperties 业务参数配置
     * @return 压缩任务执行器
     */
    @Bean("aiCompactionExecutor")
    public ThreadPoolTaskExecutor aiCompactionExecutor(AiProperties aiProperties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(aiProperties.getMemory().getCompaction().getQueueCapacity());
        executor.setThreadNamePrefix("ai-compact-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        return executor;
    }
}
