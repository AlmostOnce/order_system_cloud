package com.hbue.ordering.ai.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 知识索引的异步执行配置。
 *
 * <p>登记或替换文档后需要立即开始 embedding，但该过程可能持续几分钟，不能占用上传
 * 请求线程，因此单独开一个线程池：单机核心线程固定为 1，保证同一时刻只跑一篇文档，
 * 避免多篇大文档同时抢 CPU 拖慢对话等在线功能；队列用于吸收短时间内的连续登记。</p>
 *
 * <p>线程池不设置过大的并发：向量库与 Ollama 的吞吐远低于 CPU，多线程只会互相排队，
 * 反而让每篇文档的进度更慢。多实例部署时由索引服务内的文档级租约保证不重复写入，
 * 这里的并发只影响单实例内部的调度。</p>
 *
 * @author order-system
 * @date 2026-12-22
 */
@Configuration
@EnableAsync
public class AiKnowledgeIndexAsyncConfig {

    /**
     * 知识索引专用线程池。
     *
     * @return 单并发、带队列的线程池；关闭时等待已提交任务收尾
     */
    @Bean(name = "aiKnowledgeIndexExecutor")
    public ThreadPoolTaskExecutor aiKnowledgeIndexExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(50);
        executor.setThreadNamePrefix("ai-knowledge-index-");
        // 关闭时给正在写向量的任务留出收尾时间，避免半途中断留下需要重新清理的块。
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }
}
