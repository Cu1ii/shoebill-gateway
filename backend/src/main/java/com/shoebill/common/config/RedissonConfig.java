package com.shoebill.common.config;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.config.SingleServerConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Redisson 客户端配置：基于 {@code shoebill.redis} 构建单节点连接模式。
 * 固定连接池上限 64、最小空闲连接 8 及 30s 探活间隔；密码仅在非空白时设置，
 * Bean 销毁时通过 {@code shutdown} 释放连接资源（超时与重试参数由配置校验器强制约束）。
 */
@Configuration
public class RedissonConfig {

    @Bean(destroyMethod = "shutdown")
    public RedissonClient redissonClient(ShoebillProperties props) {
        ShoebillProperties.Redis r = props.redis();
        Config config = new Config();
        SingleServerConfig single = config.useSingleServer()
                .setAddress(r.address())
                .setDatabase(r.database())
                .setTimeout((int) r.timeout())
                .setConnectTimeout((int) r.connectTimeout())
                .setRetryAttempts(r.retryAttempts())
                .setConnectionPoolSize(64)
                .setConnectionMinimumIdleSize(8)
                .setPingConnectionInterval(30000);
        if (r.password() != null && !r.password().isBlank()) {
            single.setPassword(r.password());
        }
        return Redisson.create(config);
    }
}
