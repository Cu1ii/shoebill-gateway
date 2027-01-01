package com.shoebill.inference.internal.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.web.ApiErrorResponse;
import com.shoebill.ratelimiter.ServiceQpsGuard;
import com.shoebill.reporter.ShoebillReporter;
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

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri == null || !uri.startsWith("/v1/");
    }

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
