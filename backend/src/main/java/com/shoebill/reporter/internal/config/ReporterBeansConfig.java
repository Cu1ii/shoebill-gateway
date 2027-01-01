package com.shoebill.reporter.internal.config;

import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.reporter.ReporterModuleFactory;
import com.shoebill.reporter.ShoebillReporter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ReporterBeansConfig {

    @Bean
    public ShoebillReporter shoebillReporter(MeterRegistry meterRegistry, ShoebillProperties properties) {
        return ReporterModuleFactory.create(meterRegistry, properties.instance().id());
    }
}
