package com.shoebill.common.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.common.web.ApiErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 管理后台接口的令牌鉴权拦截器。
 * 优先读取 {@code X-Admin-Token} 请求头，兼容 {@code Authorization: Bearer <token>}；
 * 使用 {@link MessageDigest#isEqual} 做常量时间比较以降低时序侧信道风险。
 * 当未配置 {@code shoebill.security.admin-token}（空白）时直接放行；校验失败返回 401
 * 及统一的 {@code ADMIN_UNAUTHORIZED} JSON 错误响应。
 */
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
