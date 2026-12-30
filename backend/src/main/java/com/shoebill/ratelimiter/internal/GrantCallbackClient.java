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
