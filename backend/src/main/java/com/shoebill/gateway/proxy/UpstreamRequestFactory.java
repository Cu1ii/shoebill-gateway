package com.shoebill.gateway.proxy;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.ModelPolicy;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

@Component
public class UpstreamRequestFactory {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<Long, AtomicInteger> keyCursors = new ConcurrentHashMap<>();

    public UpstreamRequestFactory(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public HttpRequest buildChatCompletionRequest(
            ModelPolicy model,
            Map<String, Object> originalBody,
            boolean stream
    ) {
        List<String> keys = model.activeUpstreamKeys();
        if (keys == null || keys.isEmpty()) {
            return null;
        }
        AtomicInteger cursor = keyCursors.computeIfAbsent(model.providerId(), id -> new AtomicInteger(0));
        int idx = Math.floorMod(cursor.getAndIncrement(), keys.size());
        String selectedKey = keys.get(idx);

        Map<String, Object> rewritten = new LinkedHashMap<>(originalBody);
        rewritten.put("model", model.upstreamModel());
        if (stream) {
            Object existingOptsObj = rewritten.get("stream_options");
            Map<String, Object> streamOpts = new LinkedHashMap<>();
            if (existingOptsObj instanceof Map<?, ?> rawMap) {
                for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                    if (entry.getKey() != null) {
                        streamOpts.put(String.valueOf(entry.getKey()), entry.getValue());
                    }
                }
            }
            streamOpts.put("include_usage", Boolean.TRUE);
            rewritten.put("stream_options", streamOpts);
        }

        String jsonBody;
        try {
            jsonBody = objectMapper.writeValueAsString(rewritten);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed serializing upstream request payload", ex);
        }

        String baseUrl = model.baseUrl() == null ? "" : model.baseUrl().trim();
        while (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        String targetUri = baseUrl + "/chat/completions";

        // Deliberately do NOT set HttpRequest.timeout(...) so slow-thinking streams are governed by max_exec_seconds.
        return HttpRequest.newBuilder()
                .uri(URI.create(targetUri))
                .header("Authorization", "Bearer " + selectedKey)
                .header("Content-Type", "application/json")
                .header("Accept", stream ? "text/event-stream" : "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
    }

    public Map<String, Object> convertBody(Object raw) {
        return objectMapper.convertValue(raw, MAP_TYPE);
    }
}
