package com.shoebill.inference.internal.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.web.ApiErrorResponse;
import com.shoebill.ratelimiter.api.ServiceQpsGuard;
import com.shoebill.reporter.api.ShoebillReporter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 服务级 QPS 入口拦截过滤器：以最高优先级（{@link Ordered#HIGHEST_PRECEDENCE}）在请求进入控制器、
 * 身份鉴权及 {@code ratelimiter} 排队准入之前执行本机限流保护。
 * <p>仅拦截路径以 {@code /v1/} 开头的请求（{@link #shouldNotFilter} 放行其余路径，因此内网 grant 回调
 * {@code /internal/...} 不受该过滤器影响）。底层使用 {@link ServiceQpsGuard}（基于 Guava 非阻塞
 * {@code tryAcquire}），其阈值由 {@code InferenceWiringConfig} 监听配置事件动态热更新。</p>
 * <p>未获取到 QPS 配额时立即上报 {@link ShoebillReporter#recordServiceQpsRejected()} 指标，并直接写出
 * HTTP 429 JSON 错误响应（错误码 {@link GatewayErrorCodes#SERVICE_RATE_LIMIT}），不再继续执行过滤器链。</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ServiceQpsFilter extends OncePerRequestFilter {

    private final ServiceQpsGuard serviceQpsGuard;
    private final ShoebillReporter reporter;
    private final ObjectMapper objectMapper;

    public ServiceQpsFilter(
            ServiceQpsGuard serviceQpsGuard,
            ShoebillReporter reporter,
            ObjectMapper objectMapper
    ) {
        this.serviceQpsGuard = serviceQpsGuard;
        this.reporter = reporter;
        this.objectMapper = objectMapper;
    }

    /** 非 {@code /v1/} 前缀的请求跳过本过滤器，避免误伤内网回调等非业务推理接口。 */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri == null || !uri.startsWith("/v1/");
    }

    /** 非阻塞尝试获取服务级 QPS 许可：失败则记录指标并返回 429，成功则放行过滤器链。 */
    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        if (!serviceQpsGuard.tryAcquire()) {
            reporter.recordServiceQpsRejected();
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            objectMapper.writeValue(
                    response.getWriter(),
                    ApiErrorResponse.of(GatewayErrorCodes.SERVICE_RATE_LIMIT, "Service rate limit exceeded.")
            );
            return;
        }
        filterChain.doFilter(request, response);
    }
}
