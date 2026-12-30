package com.shoebill.gateway.config;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.config.SingleServerConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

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
