package com.shoebill.mockupstream;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Profile;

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
