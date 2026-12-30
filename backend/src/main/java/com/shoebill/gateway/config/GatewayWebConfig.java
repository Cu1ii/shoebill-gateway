package com.shoebill.gateway.config;

import com.shoebill.gateway.auth.AdminTokenInterceptor;
import com.shoebill.ratelimiter.ServiceQpsGuard;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class GatewayWebConfig implements WebMvcConfigurer {

    private final AdminTokenInterceptor adminTokenInterceptor;

    public GatewayWebConfig(AdminTokenInterceptor adminTokenInterceptor) {
        this.adminTokenInterceptor = adminTokenInterceptor;
    }

    @Bean
    public ServiceQpsGuard serviceQpsGuard(ShoebillProperties properties) {
        return new ServiceQpsGuard(properties.ratelimiter().defaultServiceQps());
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(adminTokenInterceptor)
                .addPathPatterns("/admin/api/**");
    }
}
