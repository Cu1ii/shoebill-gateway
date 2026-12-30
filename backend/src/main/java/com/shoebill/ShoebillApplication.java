package com.shoebill;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class ShoebillApplication {

    public static void main(String[] args) {
        System.setProperty("spring.threads.virtual.enabled", "false");
        SpringApplication.run(ShoebillApplication.class, args);
    }
}
