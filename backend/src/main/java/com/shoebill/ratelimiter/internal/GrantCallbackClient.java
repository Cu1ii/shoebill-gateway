package com.shoebill.ratelimiter.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 跨实例 HTTP grant 回程确认客户端。
 * 当排队请求在其他实例被授权（GRANTED）后，向其原始入口实例（ingress_url）发起
 * {@code POST /internal/ratelimiter/grant}，携带内部令牌与租约 TTL 完成租约交接确认。
 * 采用短连接超时（200ms）与请求超时（300ms）快速失败，仅 HTTP 200 视为确认成功，失败由调用方回滚已占额度。
 */
final class GrantCallbackClient {

    private static final Logger log = LoggerFactory.getLogger(GrantCallbackClient.class);

    private final HttpClient httpClient;
    private final String internalToken;
    private final long leaseTtlMs;
    private final ObjectMapper objectMapper;

    GrantCallbackClient(String internalToken, long leaseTtlMs, ObjectMapper objectMapper) {
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(200))
                .build();
        this.internalToken = internalToken;
        this.leaseTtlMs = leaseTtlMs;
        this.objectMapper = objectMapper;
    }

    /**
     * 向入口实例发送授权确认回调；返回是否收到 200 确认，异常或中断时返回 false（中断会恢复线程中断标志）。
     */
    boolean confirmGrant(String ingressUrl, String requestId) {
        if (ingressUrl == null || ingressUrl.isBlank()) {
            log.warn("Missing ingress_url for granted request {}", requestId);
            return false;
        }
        String base = ingressUrl.endsWith("/") ? ingressUrl.substring(0, ingressUrl.length() - 1) : ingressUrl;
        String targetUrl = base + "/internal/ratelimiter/grant";
        try {
            String json = objectMapper.writeValueAsString(Map.of(
                    "requestId", requestId,
                    "leaseTtlMs", leaseTtlMs
            ));
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(targetUrl))
                    .timeout(Duration.ofMillis(300))
                    .header("Content-Type", "application/json")
                    .header("X-Internal-Token", internalToken)
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<Void> resp = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            return resp.statusCode() == 200;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted during grant callback to {} for request {}", targetUrl, requestId);
            return false;
        } catch (Exception ex) {
            log.warn("Grant callback failed to {} for request {}: {}", targetUrl, requestId, ex.getMessage());
            return false;
        }
    }
}
