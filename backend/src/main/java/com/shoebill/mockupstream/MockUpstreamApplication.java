package com.shoebill.mockupstream;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Profile;

/**
 * 本地联调用的模拟上游服务启动类，独立于正式网关进程运行。
 * 启动时强制激活 {@code mock-upstream} Profile 并将端口固定为 18081，同时关闭虚拟线程；
 * 类上的 {@code @Profile} 确保该应用仅在指定 Profile 下装配，避免误入正式部署。
 */
@SpringBootApplication
@Profile("mock-upstream")
public class MockUpstreamApplication {

    public static void main(String[] args) {
        System.setProperty("spring.threads.virtual.enabled", "false");
        System.setProperty("spring.profiles.active", "mock-upstream");
        System.setProperty("server.port", "18081");
        SpringApplication.run(MockUpstreamApplication.class, args);
    }
}
