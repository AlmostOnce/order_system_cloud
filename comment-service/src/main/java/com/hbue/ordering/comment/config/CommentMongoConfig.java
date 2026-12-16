package com.hbue.ordering.comment.config;

import com.mongodb.WriteConcern;
import org.springframework.boot.mongodb.autoconfigure.MongoClientSettingsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.TimeUnit;

/**
 * 评论区 MongoDB 客户端超时与写关注配置。
 *
 * <p>Boot 4 将 Mongo 自动配置类从 {@code org.springframework.boot.autoconfigure.mongo}
 * 迁至 {@code org.springframework.boot.mongodb.autoconfigure}，定制器接口也随新包移动。</p>
 */
@Configuration(proxyBeanMethods = false)
public class CommentMongoConfig {
    /**
     * 覆盖默认 Mongo 客户端设置：收紧超时并启用带日志的多数派写关注，避免评论写入阻塞或静默丢失。
     *
     * @return Mongo 客户端设置定制器
     */
    @Bean
    public MongoClientSettingsBuilderCustomizer commentMongoTimeouts() {
        return builder -> builder
                .applyToClusterSettings(settings -> settings.serverSelectionTimeout(5, TimeUnit.SECONDS))
                .applyToSocketSettings(settings -> settings.connectTimeout(3, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS))
                .applyToConnectionPoolSettings(settings -> settings.minSize(0).maxSize(10))
                .writeConcern(WriteConcern.MAJORITY.withJournal(true));
    }
}
