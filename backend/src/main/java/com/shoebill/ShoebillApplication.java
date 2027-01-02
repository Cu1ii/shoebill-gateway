package com.shoebill;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * 网关主启动类：开启 Spring Boot 自动装配与 {@code @ConfigurationProperties} 配置属性扫描。
 * 启动前显式关闭虚拟线程（{@code spring.threads.virtual.enabled=false}），以保证线程池、
 * 阻塞 IO 及调度模型与当前并发控制实现保持一致。
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class ShoebillApplication {

    public static void main(String[] args) {
        System.setProperty("spring.threads.virtual.enabled", "false");
        SpringApplication.run(ShoebillApplication.class, args);
    }
}
