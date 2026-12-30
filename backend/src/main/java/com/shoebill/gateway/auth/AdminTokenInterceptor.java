package com.shoebill.gateway.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.gateway.config.GatewayErrorCodes;
import com.shoebill.gateway.config.ShoebillProperties;
import com.shoebill.gateway.web.ApiErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class AdminTokenInterceptor implements HandlerInterceptor {

    private final ShoebillProperties properties;
    private final ObjectMapper objectMapper;

    public AdminTokenInterceptor(ShoebillProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        String rawConfigured = properties.security() == null ? "" : properties.security().adminToken();
        if (rawConfigured == null || rawConfigured.isBlank()) {
            return true;
        }
        String configured = rawConfigured.trim();
        String candidate = extractToken(request);
        if (candidate != null && MessageDigest.isEqual(
                configured.getBytes(StandardCharsets.UTF_8),
                candidate.getBytes(StandardCharsets.UTF_8))) {
            return true;
        }
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(
                response.getWriter(),
                ApiErrorResponse.of(GatewayErrorCodes.ADMIN_UNAUTHORIZED, "Unauthorized")
        );
        return false;
    }

    private static String extractToken(HttpServletRequest request) {
        String xToken = request.getHeader("X-Admin-Token");
        if (xToken != null && !xToken.isBlank()) {
            return xToken.trim();
        }
        String auth = request.getHeader("Authorization");
        if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return auth.substring(7).trim();
        }
        return null;
    }
}
