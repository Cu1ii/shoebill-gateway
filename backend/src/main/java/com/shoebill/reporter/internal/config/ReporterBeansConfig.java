package com.shoebill.reporter.internal.config;

import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.reporter.api.ReporterModuleFactory;
import com.shoebill.reporter.api.ShoebillReporter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 上报模块 Spring Bean 装配配置，负责将 Micrometer 注册表与实例标识注入并创建上报器实例。
 */
@Configuration
public class ReporterBeansConfig {

    /**
     * 使用 MeterRegistry 与配置的实例 ID 创建上报器 Bean。
     */
    @Bean
    public ShoebillReporter shoebillReporter(MeterRegistry meterRegistry, ShoebillProperties properties) {
        return ReporterModuleFactory.create(meterRegistry, properties.instance().id());
    }
}
