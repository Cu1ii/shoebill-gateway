package com.shoebill.common.config;

import com.shoebill.common.auth.AdminTokenInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 网关 Web MVC 与后台任务配置：开启 Spring 定时任务调度（{@code @EnableScheduling}），
 * 并将管理端令牌拦截器仅挂载到 {@code /admin/api/**} 路径，不影响对外模型推理接口。
 */
@Configuration
@EnableScheduling
public class AdminWebConfig implements WebMvcConfigurer {

    private final AdminTokenInterceptor adminTokenInterceptor;

    public AdminWebConfig(AdminTokenInterceptor adminTokenInterceptor) {
        this.adminTokenInterceptor = adminTokenInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(adminTokenInterceptor)
                .addPathPatterns("/admin/api/**");
    }
}
