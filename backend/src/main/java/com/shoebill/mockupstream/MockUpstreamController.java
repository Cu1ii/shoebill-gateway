package com.shoebill.mockupstream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Mock upstream OpenAI-compatible endpoint and ground-truth ledger.
 * Uses only platform threads scheduled via ScheduledExecutorService; no blocking sleeps.
 */
@RestController
@Profile("mock-upstream")
public class MockUpstreamController {

    private static final int MAX_RECENT_DETAILS = 200;
    private static final String TOKEN_WORD = "hello ";
    private static final String WILDCARD_MODEL = "*";

    private final ObjectMapper objectMapper;
    private final ScheduledExecutorService executor;
    private final Map<String, ModelConfig> configs = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> keyUsageCounts = new ConcurrentHashMap<>();
    private final Map<String, ConcurrentLinkedQueue<String>> accountScripts = new ConcurrentHashMap<>();
    private final List<Map<String, Object>> invocationLog = new ArrayList<>();
    private final Deque<RequestDetail> recentDetails = new ArrayDeque<>();
    private final List<RequestContext> activeContexts = new ArrayList<>();

    private final AtomicLong receivedTotal = new AtomicLong();
    private final AtomicLong http200Started = new AtomicLong();
    private final AtomicLong http429Sent = new AtomicLong();
    private final AtomicLong http5xxSent = new AtomicLong();
    private final AtomicLong clientAbortedSeen = new AtomicLong();
    private final AtomicLong cancelStoppedGeneration = new AtomicLong();
    private final AtomicLong completedGeneration = new AtomicLong();
    private final AtomicLong midStreamErrorSent = new AtomicLong();
    private final AtomicLong resetEpoch = new AtomicLong();

    private final Object activeLock = new Object();
    private final Object recentLock = new Object();

    public MockUpstreamController(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        ThreadFactory threadFactory = new ThreadFactory() {
            private final AtomicInteger sequence = new AtomicInteger(1);

            @Override
            public Thread newThread(Runnable r) {
                return Thread.ofPlatform()
                        .name("mock-upstream-sched-" + sequence.getAndIncrement())
                        .daemon(true)
                        .unstarted(r);
            }
        };
        int poolSize = Math.max(16, Runtime.getRuntime().availableProcessors() * 2);
        this.executor = Executors.newScheduledThreadPool(poolSize, threadFactory);
        this.configs.put(WILDCARD_MODEL, ModelConfig.defaults());
    }

    @PreDestroy
    public void shutdown() {
        resetEpoch.incrementAndGet();
        synchronized (activeLock) {
            for (RequestContext ctx : activeContexts) {
                ctx.finished.set(true);
                cancelPending(ctx);
            }
            activeContexts.clear();
        }
        executor.shutdownNow();
    }

    @PostMapping(value = "/_mock/oauth/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<Map<String, Object>> mockOAuthToken(
            @RequestBody(required = false) String formBody
    ) {
        String body = formBody == null ? "" : formBody;
        if (body.contains("invalid_grant")) {
            return ResponseEntity.status(401).body(Map.of(
                    "error", "invalid_grant",
                    "error_description", "Refresh token revoked"
            ));
        }
        String accountId = "mock-chatgpt-acct-001";
        String headerJson = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String payloadRaw = "{\"email\":\"mock-pro@example.com\",\"https://api.openai.com/auth\":{\"chatgpt_account_id\":\""
                + accountId + "\"}}";
        String payloadJson = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payloadRaw.getBytes(StandardCharsets.UTF_8));
        String idToken = headerJson + "." + payloadJson + ".sig";
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return ResponseEntity.ok(Map.of(
                "access_token", "mock-access-" + suffix,
                "refresh_token", "mock-refresh-" + suffix,
                "id_token", idToken,
                "token_type", "Bearer",
                "expires_in", 3600
        ));
    }

    @PostMapping("/v1/systemone")
    public ResponseEntity<Map<String, Object>> mockSystemOne(@RequestBody(required = false) JsonNode body) {
        receivedTotal.incrementAndGet();
        http200Started.incrementAndGet();
        completedGeneration.incrementAndGet();
        String model = body != null ? body.path("model").asText("jev-latest") : "jev-latest";
        Map<String, Object> answers = new LinkedHashMap<>();
        if (body != null && body.has("questions") && body.get("questions").isObject()) {
            var it = body.get("questions").fields();
            while (it.hasNext()) {
                var entry = it.next();
                String qType = entry.getValue().path("type").asText("noul");
                if ("choice".equals(qType)) {
                    String choice = entry.getValue().path("options").isArray()
                            && !entry.getValue().path("options").isEmpty()
                            ? entry.getValue().path("options").get(0).asText("ok")
                            : "ok";
                    answers.put(entry.getKey(), Map.of("type", "choice", "choice", choice));
                } else {
                    answers.put(entry.getKey(), Map.of("type", qType, qType, 0.95));
                }
            }
        }
        return ResponseEntity.ok(Map.of(
                "model", model,
                "answers", answers,
                "usage", Map.of("input_tokens", 18, "output_tokens", 6)
        ));
    }

    @PostMapping({"/v1/responses", "/backend-api/codex/responses"})
    public ResponseEntity<SseEmitter> mockResponses(
            @RequestBody(required = false) JsonNode body,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = "chatgpt-account-id", required = false) String chatgptAccountId) {
        receivedTotal.incrementAndGet();
        http200Started.incrementAndGet();
        String model = body != null ? body.path("model").asText("mock-responses") : "mock-responses";
        SseEmitter emitter = new SseEmitter(0L);
        executor.schedule(() -> {
            try {
                emitter.send(SseEmitter.event().name("response.reasoning_summary_text.delta")
                        .data("{\"type\":\"response.reasoning_summary_text.delta\",\"delta\":\"thinking \"}"));
                emitter.send(SseEmitter.event().name("response.output_text.delta")
                        .data("{\"type\":\"response.output_text.delta\",\"delta\":\"hello from " + model + "\"}"));
                emitter.send(SseEmitter.event().name("response.completed")
                        .data("{\"type\":\"response.completed\",\"response\":{\"usage\":{\"input_tokens\":12,\"input_tokens_details\":{\"cached_tokens\":4},\"output_tokens\":6,\"output_tokens_details\":{\"reasoning_tokens\":2}}}}"));
                emitter.complete();
                completedGeneration.incrementAndGet();
            } catch (Exception ex) {
                emitter.completeWithError(ex);
            }
        }, 5L, TimeUnit.MILLISECONDS);
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .body(emitter);
    }

    @PostMapping("/v1/chat/completions")
    public ResponseEntity<ResponseBodyEmitter> chatCompletions(
            @RequestBody(required = false) JsonNode body,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {

        long epoch = resetEpoch.get();
        String model = body != null && body.get("model") != null ? body.path("model").asText("unknown") : "unknown";
        boolean stream = body != null && body.path("stream").asBoolean(false);
        boolean includeUsage = body != null && body.path("stream_options").path("include_usage").asBoolean(false);
        int promptTokens = estimatePromptTokens(body);
        String keyFingerprint = keyFingerprint(authorization);

        receivedTotal.incrementAndGet();
        keyUsageCounts.computeIfAbsent(keyFingerprint, k -> new AtomicLong()).incrementAndGet();

        String scriptedAction = pollScriptedAction(keyFingerprint);
        if (scriptedAction != null && !"SUCCESS".equals(scriptedAction)) {
            return executeScriptedAction(scriptedAction, keyFingerprint, model, promptTokens, stream);
        }
        recordInvocation(keyFingerprint, model, scriptedAction == null ? "NORMAL" : "SUCCESS", 200);

        ModelConfig cfg = resolveConfig(model);
        int cachedPromptTokens = computeCachedTokens(promptTokens, cfg.cacheHitRatio);
        boolean pre429 = cfg.rate429PreFirstByte > 0 && cfg.random.nextDouble() < cfg.rate429PreFirstByte;
        boolean pre5xx = !pre429 && cfg.rate5xx > 0 && cfg.random.nextDouble() < cfg.rate5xx;

        double rateMid = cfg.rate429MidStream;
        boolean midStreamError = !pre429 && !pre5xx && stream && rateMid > 0 && cfg.random.nextDouble() < rateMid;
        int midStreamFailAt = 0;
        if (midStreamError) {
            midStreamFailAt = cfg.outputTokens <= 1 ? 1 : 1 + cfg.random.nextInt(cfg.outputTokens - 1);
        }

        long preDelayMs = Math.max(0L, Math.max(cfg.firstByteDelayMs, cfg.latencyMs));
        long intervalMs = cfg.effectiveTokenIntervalMs();

        if (pre429 || pre5xx) {
            int status = pre429 ? 429 : (cfg.random.nextBoolean() ? 500 : 502);
            ResponseBodyEmitter emitter = new ResponseBodyEmitter(0L);
            RequestContext ctx = new RequestContext(
                    epoch, model, false, includeUsage, promptTokens, cachedPromptTokens, false,
                    cfg.outputTokens, intervalMs, cfg.supportsCancel, emitter, null);
            ctx.detail.httpStatus = status;
            registerContext(ctx);

            emitter.onCompletion(() -> onEmitterClosed(ctx));
            emitter.onTimeout(() -> onClientAbortSignal(ctx));
            emitter.onError(err -> onClientAbortSignal(ctx));

            String errorJson = buildErrorJson(pre429 ? "Mock rate limit exceeded (429)" : "Mock upstream server error",
                    pre429 ? "rate_limit_error" : "server_error", pre429 ? "rate_limit_exceeded" : "server_error");
            byte[] payload = errorJson.getBytes(StandardCharsets.UTF_8);

            ScheduledFuture<?> future = executor.schedule(() -> {
                if (ctx.finished.get() || ctx.epoch != resetEpoch.get()) {
                    return;
                }
                ctx.finished.set(true);
                ctx.normalDone = true;
                removeActiveContext(ctx);
                ctx.detail.endedAtMs = System.currentTimeMillis();
                if (epoch == resetEpoch.get()) {
                    if (pre429) {
                        http429Sent.incrementAndGet();
                    } else {
                        http5xxSent.incrementAndGet();
                    }
                }
                try {
                    emitter.send(payload, MediaType.APPLICATION_JSON);
                    emitter.complete();
                } catch (Exception ignored) {
                    // Client already closed before error body could be delivered.
                }
            }, preDelayMs, TimeUnit.MILLISECONDS);
            ctx.pendingFuture.set(future);

            ResponseEntity.BodyBuilder builder = ResponseEntity.status(status)
                    .contentType(MediaType.APPLICATION_JSON);
            if (pre429) {
                builder.header(HttpHeaders.RETRY_AFTER, "1");
            }
            return builder.body(emitter);
        }

        SseEmitter sseEmitter = stream ? new SseEmitter(0L) : null;
        ResponseBodyEmitter emitter = stream ? sseEmitter : new ResponseBodyEmitter(0L);
        RequestContext ctx = new RequestContext(
                epoch, model, stream, includeUsage, promptTokens, cachedPromptTokens, midStreamError,
                cfg.outputTokens, intervalMs, cfg.supportsCancel, emitter, sseEmitter);
        ctx.midStreamFailAt = midStreamFailAt;
        registerContext(ctx);

        emitter.onCompletion(() -> onEmitterClosed(ctx));
        emitter.onTimeout(() -> onClientAbortSignal(ctx));
        emitter.onError(err -> onClientAbortSignal(ctx));

        ScheduledFuture<?> future = executor.schedule(() -> runGenerationStep(ctx), preDelayMs, TimeUnit.MILLISECONDS);
        ctx.pendingFuture.set(future);

        if (stream) {
            return ResponseEntity.ok()
                    .contentType(MediaType.TEXT_EVENT_STREAM)
                    .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                    .body(emitter);
        }
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body(emitter);
    }

    @PostMapping("/_mock/config")
    public Map<String, Object> updateConfig(@RequestBody(required = false) JsonNode body) {
        String key = WILDCARD_MODEL;
        if (body != null && body.get("model") != null && body.get("model").isTextual()
                && !body.path("model").asText().isBlank()) {
            key = body.path("model").asText();
        }

        ModelConfig updated;
        synchronized (configs) {
            ModelConfig base = configs.get(key);
            if (base == null) {
                base = resolveConfig(WILDCARD_MODEL).copy();
            } else {
                base = base.copy();
            }
            base.applyOverrides(body);
            configs.put(key, base);
            updated = base.copy();
        }
        return updated.toView(key);
    }

    @PostMapping("/_mock/account-script")
    public Map<String, Object> configureAccountScript(@RequestBody JsonNode body) {
        String rawKey = body != null && body.hasNonNull("accountKey") ? body.get("accountKey").asText("") : "";
        String fp = keyFingerprint("Bearer " + rawKey);
        ConcurrentLinkedQueue<String> queue = new ConcurrentLinkedQueue<>();
        if (body != null && body.has("actions") && body.get("actions").isArray()) {
            for (JsonNode act : body.get("actions")) {
                if (act.isTextual() && !act.asText().isBlank()) {
                    queue.offer(act.asText().trim().toUpperCase());
                }
            }
        }
        if (queue.isEmpty()) {
            accountScripts.remove(fp);
        } else {
            accountScripts.put(fp, queue);
        }
        return Map.of("ok", true, "keyFingerprint", fp, "queuedActions", queue.size());
    }

    @PostMapping("/_mock/reset")
    public Map<String, Object> reset() {
        resetEpoch.incrementAndGet();

        List<RequestContext> toCancel;
        synchronized (activeLock) {
            toCancel = new ArrayList<>(activeContexts);
            activeContexts.clear();
        }
        for (RequestContext ctx : toCancel) {
            ctx.finished.set(true);
            cancelPending(ctx);
            try {
                ctx.emitter.complete();
            } catch (Exception ignored) {
                // Ignore errors while closing cancelled emitters.
            }
        }
        synchronized (recentLock) {
            recentDetails.clear();
        }
        synchronized (configs) {
            configs.clear();
            configs.put(WILDCARD_MODEL, ModelConfig.defaults());
        }
        keyUsageCounts.clear();
        accountScripts.clear();
        synchronized (recentLock) {
            invocationLog.clear();
        }
        receivedTotal.set(0);
        http200Started.set(0);
        http429Sent.set(0);
        http5xxSent.set(0);
        clientAbortedSeen.set(0);
        cancelStoppedGeneration.set(0);
        completedGeneration.set(0);
        midStreamErrorSent.set(0);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("reset", true);
        return result;
    }

    @GetMapping("/_mock/stats")
    public Map<String, Object> stats() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("receivedTotal", receivedTotal.get());
        result.put("http200Started", http200Started.get());
        result.put("http429Sent", http429Sent.get());
        result.put("http5xxSent", http5xxSent.get());
        result.put("clientAbortedSeen", clientAbortedSeen.get());
        result.put("cancelStoppedGeneration", cancelStoppedGeneration.get());
        result.put("completedGeneration", completedGeneration.get());
        result.put("midStreamErrorSent", midStreamErrorSent.get());

        long stillStreaming = 0L;
        synchronized (activeLock) {
            for (RequestContext ctx : activeContexts) {
                if (ctx.stream && !ctx.finished.get()) {
                    stillStreaming++;
                }
            }
        }
        result.put("stillStreaming", stillStreaming);

        Map<String, Long> keyCounts = new LinkedHashMap<>();
        keyUsageCounts.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> keyCounts.put(e.getKey(), e.getValue().get()));
        result.put("keyUsageCounts", keyCounts);

        List<Map<String, Object>> details = new ArrayList<>();
        synchronized (recentLock) {
            for (RequestDetail detail : recentDetails) {
                details.add(detail.toView());
            }
            result.put("invocationLog", new ArrayList<>(invocationLog));
        }
        result.put("recentRequests", details);

        Map<String, Object> configView = new LinkedHashMap<>();
        synchronized (configs) {
            configs.forEach((k, v) -> configView.put(k, v.toView(k)));
        }
        result.put("configs", configView);
        return result;
    }

    private void runGenerationStep(RequestContext ctx) {
        if (ctx.finished.get() || ctx.epoch != resetEpoch.get()) {
            return;
        }

        if (!ctx.http200Counted.compareAndSet(false, true)) {
            // Already counted on an earlier token step.
        } else if (ctx.epoch == resetEpoch.get()) {
            http200Started.incrementAndGet();
        }

        if (ctx.midStreamError && ctx.stream && ctx.generatedTokens.get() >= ctx.midStreamFailAt) {
            ctx.finished.set(true);
            ctx.normalDone = true;
            removeActiveContext(ctx);
            ctx.detail.endedAtMs = System.currentTimeMillis();
            ctx.detail.completed = false;
            if (ctx.epoch == resetEpoch.get()) {
                midStreamErrorSent.incrementAndGet();
            }
            String errorJson = buildErrorJson("Mock mid-stream rate limit exceeded", "rate_limit_error", "rate_limit_exceeded");
            try {
                if (ctx.sseEmitter != null) {
                    ctx.sseEmitter.send(SseEmitter.event().data(errorJson));
                }
                ctx.emitter.complete();
            } catch (Exception ignored) {
                // Socket already closed.
            }
            return;
        }

        int tokenIndex = ctx.generatedTokens.get();
        if (tokenIndex < ctx.outputTokens) {
            try {
                if (ctx.stream && ctx.sseEmitter != null) {
                    boolean first = tokenIndex == 0;
                    boolean last = tokenIndex == ctx.outputTokens - 1 && !ctx.midStreamError;
                    String chunk = buildChunkJson(ctx, TOKEN_WORD, first, last);
                    ctx.sseEmitter.send(SseEmitter.event().data(chunk));
                }
            } catch (IOException | IllegalStateException ex) {
                onWriteFailure(ctx, ex);
                if (ctx.supportsCancel) {
                    return;
                }
            } catch (Exception ex) {
                onWriteFailure(ctx, ex);
                if (ctx.supportsCancel) {
                    return;
                }
            }
            ctx.generatedTokens.incrementAndGet();
            ctx.detail.generatedTokens = ctx.generatedTokens.get();
        }

        if (ctx.finished.get()) {
            return;
        }

        if (ctx.generatedTokens.get() >= ctx.outputTokens) {
            finishNormalGeneration(ctx);
            return;
        }

        ScheduledFuture<?> next = executor.schedule(() -> runGenerationStep(ctx), ctx.tokenIntervalMs, TimeUnit.MILLISECONDS);
        ctx.pendingFuture.set(next);
    }

    private void finishNormalGeneration(RequestContext ctx) {
        ctx.finished.set(true);
        ctx.normalDone = true;
        ctx.pendingFuture.set(null);
        removeActiveContext(ctx);
        ctx.detail.endedAtMs = System.currentTimeMillis();
        ctx.detail.completed = true;
        if (ctx.epoch == resetEpoch.get()) {
            completedGeneration.incrementAndGet();
        }

        int completionTokens = ctx.generatedTokens.get();
        try {
            if (ctx.stream && ctx.sseEmitter != null) {
                if (ctx.includeUsage) {
                    ctx.sseEmitter.send(SseEmitter.event().data(buildUsageChunkJson(ctx, completionTokens)));
                }
                ctx.sseEmitter.send(SseEmitter.event().data("[DONE]"));
            } else {
                String json = buildCompletionJson(ctx, completionTokens);
                ctx.emitter.send(json.getBytes(StandardCharsets.UTF_8), MediaType.APPLICATION_JSON);
            }
        } catch (Exception ex) {
            recordAbortOnly(ctx);
        } finally {
            try {
                ctx.emitter.complete();
            } catch (Exception ignored) {
                // Ignore close failures after completion bookkeeping.
            }
        }
    }

    private void onEmitterClosed(RequestContext ctx) {
        if (ctx.finished.get() || ctx.normalDone) {
            return;
        }
        // Premature completion without our normal finish is treated as client disconnect.
        onClientAbortSignal(ctx);
    }

    private void onWriteFailure(RequestContext ctx, Exception ex) {
        if (ctx.supportsCancel) {
            if (ctx.finished.compareAndSet(false, true)) {
                ctx.normalDone = false;
                cancelPending(ctx);
                removeActiveContext(ctx);
                ctx.detail.endedAtMs = System.currentTimeMillis();
                ctx.detail.completed = false;
                recordAbortOnly(ctx);
                if (ctx.epoch == resetEpoch.get()) {
                    cancelStoppedGeneration.incrementAndGet();
                }
                try {
                    ctx.emitter.complete();
                } catch (Exception ignored) {
                    // Ignore secondary close error.
                }
            }
        } else {
            recordAbortOnly(ctx);
        }
    }

    private void onClientAbortSignal(RequestContext ctx) {
        if (ctx.finished.get() || ctx.normalDone) {
            return;
        }
        if (!ctx.supportsCancel) {
            recordAbortOnly(ctx);
            return;
        }
        if (ctx.finished.compareAndSet(false, true)) {
            cancelPending(ctx);
            removeActiveContext(ctx);
            ctx.detail.endedAtMs = System.currentTimeMillis();
            ctx.detail.completed = false;
            recordAbortOnly(ctx);
            if (ctx.epoch == resetEpoch.get()) {
                cancelStoppedGeneration.incrementAndGet();
            }
        }
    }

    private void recordAbortOnly(RequestContext ctx) {
        if (ctx.abortRecorded.compareAndSet(false, true)) {
            ctx.detail.aborted = true;
            if (ctx.epoch == resetEpoch.get()) {
                clientAbortedSeen.incrementAndGet();
            }
        }
    }

    private static void cancelPending(RequestContext ctx) {
        ScheduledFuture<?> future = ctx.pendingFuture.getAndSet(null);
        if (future != null) {
            future.cancel(false);
        }
    }

    private void registerContext(RequestContext ctx) {
        synchronized (activeLock) {
            activeContexts.add(ctx);
        }
        synchronized (recentLock) {
            recentDetails.addLast(ctx.detail);
            while (recentDetails.size() > MAX_RECENT_DETAILS) {
                recentDetails.removeFirst();
            }
        }
    }

    private void removeActiveContext(RequestContext ctx) {
        synchronized (activeLock) {
            activeContexts.remove(ctx);
        }
    }

    private String pollScriptedAction(String keyFingerprint) {
        ConcurrentLinkedQueue<String> q = accountScripts.get(keyFingerprint);
        return q == null ? null : q.poll();
    }

    private void recordInvocation(String keyFingerprint, String model, String action, int status) {
        synchronized (recentLock) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("seq", invocationLog.size() + 1);
            entry.put("keyFingerprint", keyFingerprint);
            entry.put("model", model);
            entry.put("action", action);
            entry.put("httpStatus", status);
            entry.put("timestampMs", System.currentTimeMillis());
            invocationLog.add(entry);
        }
    }

    private ResponseEntity<ResponseBodyEmitter> executeScriptedAction(
            String action,
            String keyFingerprint,
            String model,
            int promptTokens,
            boolean stream
    ) {
        switch (action) {
            case "AUTH_401" -> {
                recordInvocation(keyFingerprint, model, action, 401);
                ResponseBodyEmitter emitter = new ResponseBodyEmitter(0L);
                executor.schedule(() -> {
                    try {
                        emitter.send(buildErrorJson("Invalid upstream API key", "authentication_error", "invalid_api_key")
                                .getBytes(StandardCharsets.UTF_8), MediaType.APPLICATION_JSON);
                        emitter.complete();
                    } catch (Exception ignored) {}
                }, 5L, TimeUnit.MILLISECONDS);
                return ResponseEntity.status(401).contentType(MediaType.APPLICATION_JSON).body(emitter);
            }
            case "ACCOUNT_429", "MODEL_429" -> {
                boolean isAcct = "ACCOUNT_429".equals(action);
                recordInvocation(keyFingerprint, model, action, 429);
                http429Sent.incrementAndGet();
                ResponseBodyEmitter emitter = new ResponseBodyEmitter(0L);
                String errJson = buildErrorJson(
                        isAcct ? "Account rate limit exceeded" : "Model rate limit exceeded",
                        "rate_limit_error",
                        isAcct ? "account_rate_limit" : "model_rate_limit");
                executor.schedule(() -> {
                    try {
                        emitter.send(errJson.getBytes(StandardCharsets.UTF_8), MediaType.APPLICATION_JSON);
                        emitter.complete();
                    } catch (Exception ignored) {}
                }, 5L, TimeUnit.MILLISECONDS);
                return ResponseEntity.status(429)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-RateLimit-Scope", isAcct ? "account" : "model")
                        .header(HttpHeaders.RETRY_AFTER, "2")
                        .body(emitter);
            }
            case "HEARTBEAT_THEN_DROP", "ROLE_ONLY_THEN_DROP",
                    "CONTENT_THEN_DROP", "REASONING_THEN_DROP", "TOOL_CALL_THEN_DROP" -> {
                recordInvocation(keyFingerprint, model, action, 200);
                SseEmitter emitter = new SseEmitter(0L);
                executor.schedule(() -> {
                    try {
                        if ("HEARTBEAT_THEN_DROP".equals(action)) {
                            emitter.send(SseEmitter.event().comment("heartbeat"));
                        } else if ("ROLE_ONLY_THEN_DROP".equals(action)) {
                            emitter.send(SseEmitter.event().data("{\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\"}}]}"));
                        } else if ("CONTENT_THEN_DROP".equals(action)) {
                            emitter.send(SseEmitter.event().data("{\"choices\":[{\"index\":0,\"delta\":{\"content\":\"partial\"}}]}"));
                        } else if ("REASONING_THEN_DROP".equals(action)) {
                            emitter.send(SseEmitter.event().data("{\"choices\":[{\"index\":0,\"delta\":{\"reasoning_content\":\"thinking\"}}]}"));
                        } else {
                            emitter.send(SseEmitter.event().data("{\"choices\":[{\"index\":0,\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\"}]}}]}"));
                        }
                        emitter.completeWithError(new IOException("Simulated upstream stream drop: " + action));
                    } catch (Exception ex) {
                        emitter.completeWithError(ex);
                    }
                }, 10L, TimeUnit.MILLISECONDS);
                return ResponseEntity.ok()
                        .contentType(MediaType.TEXT_EVENT_STREAM)
                        .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                        .body(emitter);
            }
            default -> {
                recordInvocation(keyFingerprint, model, action, 502);
                ResponseBodyEmitter emitter = new ResponseBodyEmitter(0L);
                executor.schedule(() -> {
                    try {
                        emitter.send(buildErrorJson("Upstream error", "server_error", "bad_gateway")
                                .getBytes(StandardCharsets.UTF_8), MediaType.APPLICATION_JSON);
                        emitter.complete();
                    } catch (Exception ignored) {}
                }, 5L, TimeUnit.MILLISECONDS);
                return ResponseEntity.status(502).contentType(MediaType.APPLICATION_JSON).body(emitter);
            }
        }
    }

    private ModelConfig resolveConfig(String model) {
        ModelConfig exact = configs.get(model);
        if (exact != null) {
            return exact;
        }
        return configs.get(WILDCARD_MODEL);
    }

    private String buildChunkJson(RequestContext ctx, String content, boolean first, boolean last) {
        Map<String, Object> root = baseChunkRoot(ctx);
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        Map<String, Object> delta = new LinkedHashMap<>();
        if (first) {
            delta.put("role", "assistant");
        }
        delta.put("content", content);
        choice.put("delta", delta);
        choice.put("finish_reason", last ? "stop" : null);
        root.put("choices", List.of(choice));
        return writeJson(root);
    }

    private String buildUsageChunkJson(RequestContext ctx, int completionTokens) {
        Map<String, Object> root = baseChunkRoot(ctx);
        root.put("choices", List.of());
        root.put("usage", buildUsage(ctx.promptTokens, ctx.cachedPromptTokens, completionTokens));
        return writeJson(root);
    }

    private String buildCompletionJson(RequestContext ctx, int completionTokens) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("id", ctx.id);
        root.put("object", "chat.completion");
        root.put("created", ctx.createdSeconds);
        root.put("model", ctx.model);

        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        String content = TOKEN_WORD.repeat(Math.max(0, completionTokens)).stripTrailing();
        message.put("content", content);

        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        choice.put("message", message);
        choice.put("finish_reason", "stop");
        root.put("choices", List.of(choice));
        root.put("usage", buildUsage(ctx.promptTokens, ctx.cachedPromptTokens, completionTokens));
        return writeJson(root);
    }

    private Map<String, Object> baseChunkRoot(RequestContext ctx) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("id", ctx.id);
        root.put("object", "chat.completion.chunk");
        root.put("created", ctx.createdSeconds);
        root.put("model", ctx.model);
        return root;
    }

    private Map<String, Object> buildUsage(int promptTokens, int cachedPromptTokens, int completionTokens) {
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("prompt_tokens", promptTokens);
        usage.put("completion_tokens", completionTokens);
        usage.put("total_tokens", promptTokens + completionTokens);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("cached_tokens", cachedPromptTokens);
        usage.put("prompt_tokens_details", details);
        return usage;
    }

    private static int computeCachedTokens(int promptTokens, BigDecimal cacheHitRatio) {
        if (promptTokens <= 0 || cacheHitRatio == null || cacheHitRatio.compareTo(BigDecimal.ZERO) <= 0) {
            return 0;
        }
        int computed = BigDecimal.valueOf(promptTokens)
                .multiply(cacheHitRatio)
                .setScale(0, RoundingMode.FLOOR)
                .intValueExact();
        return Math.max(0, Math.min(promptTokens, computed));
    }

    private String buildErrorJson(String message, String type, String code) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("message", message);
        error.put("type", type);
        error.put("param", null);
        error.put("code", code);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("error", error);
        return writeJson(root);
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "{\"error\":{\"message\":\"serialization failure\",\"type\":\"server_error\"}}";
        }
    }

    private static int estimatePromptTokens(JsonNode body) {
        if (body == null) {
            return 1;
        }
        JsonNode messages = body.get("messages");
        if (messages == null || !messages.isArray()) {
            return 1;
        }
        long chars = 0L;
        for (JsonNode msg : messages) {
            JsonNode content = msg.get("content");
            if (content != null && content.isTextual()) {
                chars += content.asText().length();
            } else if (content != null && content.isArray()) {
                chars += content.toString().length();
            }
        }
        return (int) Math.max(1L, Math.min(Integer.MAX_VALUE, chars / 4L));
    }

    private static String keyFingerprint(String authorization) {
        String raw = authorization == null ? "" : authorization.trim();
        if (raw.regionMatches(true, 0, "Bearer ", 0, 7)) {
            raw = raw.substring(7).trim();
        }
        if (raw.isEmpty()) {
            return "anonymous";
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder("sha256:");
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", hash[i]));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return "hash:" + Integer.toHexString(raw.hashCode());
        }
    }

    private static final class ModelConfig {
        long latencyMs;
        long firstByteDelayMs;
        int outputTokens;
        long tokenIntervalMs;
        Long outputDurationMs;
        double rate429PreFirstByte;
        double rate429MidStream;
        double rate5xx;
        boolean supportsCancel;
        BigDecimal cacheHitRatio;
        long seed;
        Random random;

        static ModelConfig defaults() {
            ModelConfig cfg = new ModelConfig();
            cfg.latencyMs = 0L;
            cfg.firstByteDelayMs = 200L;
            cfg.outputTokens = 32;
            cfg.tokenIntervalMs = 20L;
            cfg.outputDurationMs = null;
            cfg.rate429PreFirstByte = 0.0;
            cfg.rate429MidStream = 0.0;
            cfg.rate5xx = 0.0;
            cfg.supportsCancel = true;
            cfg.cacheHitRatio = BigDecimal.ZERO;
            cfg.seed = 42L;
            cfg.random = new Random(cfg.seed);
            return cfg;
        }

        ModelConfig copy() {
            ModelConfig copy = new ModelConfig();
            copy.latencyMs = latencyMs;
            copy.firstByteDelayMs = firstByteDelayMs;
            copy.outputTokens = outputTokens;
            copy.tokenIntervalMs = tokenIntervalMs;
            copy.outputDurationMs = outputDurationMs;
            copy.rate429PreFirstByte = rate429PreFirstByte;
            copy.rate429MidStream = rate429MidStream;
            copy.rate5xx = rate5xx;
            copy.supportsCancel = supportsCancel;
            copy.cacheHitRatio = cacheHitRatio;
            copy.seed = seed;
            copy.random = new Random(seed);
            return copy;
        }

        void applyOverrides(JsonNode body) {
            if (body != null) {
                if (body.hasNonNull("latencyMs")) {
                    latencyMs = Math.max(0L, body.path("latencyMs").asLong());
                }
                if (body.hasNonNull("firstByteDelayMs")) {
                    firstByteDelayMs = Math.max(0L, body.path("firstByteDelayMs").asLong());
                }
                if (body.hasNonNull("outputTokens")) {
                    outputTokens = (int) Math.max(0L, Math.min(1_000_000L, body.path("outputTokens").asLong()));
                }
                if (body.hasNonNull("tokenIntervalMs")) {
                    tokenIntervalMs = Math.max(0L, body.path("tokenIntervalMs").asLong());
                    outputDurationMs = null;
                }
                if (body.hasNonNull("outputDurationMs")) {
                    outputDurationMs = Math.max(1L, body.path("outputDurationMs").asLong());
                }
                if (body.hasNonNull("rate429PreFirstByte")) {
                    rate429PreFirstByte = clampRate(body.path("rate429PreFirstByte").asDouble());
                }
                if (body.hasNonNull("rate429MidStream")) {
                    rate429MidStream = clampRate(body.path("rate429MidStream").asDouble());
                }
                if (body.hasNonNull("rate5xx")) {
                    rate5xx = clampRate(body.path("rate5xx").asDouble());
                }
                if (body.hasNonNull("supportsCancel")) {
                    supportsCancel = body.path("supportsCancel").asBoolean(true);
                }
                if (body.hasNonNull("cacheHitRatio")) {
                    cacheHitRatio = clampDecimalRatio(body.path("cacheHitRatio").decimalValue());
                }
                if (body.hasNonNull("seed")) {
                    seed = body.path("seed").asLong();
                }
            }
            random = new Random(seed);
        }

        long effectiveTokenIntervalMs() {
            if (outputDurationMs != null && outputDurationMs > 0 && outputTokens > 0) {
                return Math.max(1L, outputDurationMs / outputTokens);
            }
            return Math.max(0L, tokenIntervalMs);
        }

        Map<String, Object> toView(String modelKey) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("model", modelKey);
            view.put("latencyMs", latencyMs);
            view.put("firstByteDelayMs", firstByteDelayMs);
            view.put("outputTokens", outputTokens);
            view.put("tokenIntervalMs", tokenIntervalMs);
            if (outputDurationMs != null) {
                view.put("outputDurationMs", outputDurationMs);
            }
            view.put("rate429PreFirstByte", rate429PreFirstByte);
            view.put("rate429MidStream", rate429MidStream);
            view.put("rate5xx", rate5xx);
            view.put("supportsCancel", supportsCancel);
            view.put("cacheHitRatio", cacheHitRatio);
            view.put("seed", seed);
            return view;
        }

        private static double clampRate(double value) {
            return Math.max(0.0, Math.min(1.0, value));
        }

        private static BigDecimal clampDecimalRatio(BigDecimal value) {
            if (value == null || value.compareTo(BigDecimal.ZERO) < 0) {
                return BigDecimal.ZERO;
            }
            if (value.compareTo(BigDecimal.ONE) > 0) {
                return BigDecimal.ONE;
            }
            return value;
        }
    }

    private static final class RequestContext {
        final long epoch;
        final String id = "chatcmpl-mock-" + UUID.randomUUID().toString().replace("-", "");
        final long createdSeconds = System.currentTimeMillis() / 1000L;
        final long startedAtMs = System.currentTimeMillis();
        final String model;
        final boolean stream;
        final boolean includeUsage;
        final int promptTokens;
        final int cachedPromptTokens;
        final boolean midStreamError;
        final int outputTokens;
        final long tokenIntervalMs;
        final boolean supportsCancel;
        final ResponseBodyEmitter emitter;
        final SseEmitter sseEmitter;
        final RequestDetail detail;
        final AtomicBoolean finished = new AtomicBoolean(false);
        final AtomicBoolean abortRecorded = new AtomicBoolean(false);
        final AtomicBoolean http200Counted = new AtomicBoolean(false);
        final AtomicInteger generatedTokens = new AtomicInteger(0);
        final AtomicReference<ScheduledFuture<?>> pendingFuture = new AtomicReference<>();
        volatile boolean normalDone = false;
        volatile int midStreamFailAt = 0;

        RequestContext(long epoch, String model, boolean stream, boolean includeUsage, int promptTokens,
                       int cachedPromptTokens, boolean midStreamError, int outputTokens, long tokenIntervalMs,
                       boolean supportsCancel, ResponseBodyEmitter emitter, SseEmitter sseEmitter) {
            this.epoch = epoch;
            this.model = model;
            this.stream = stream;
            this.includeUsage = includeUsage;
            this.promptTokens = promptTokens;
            this.cachedPromptTokens = cachedPromptTokens;
            this.midStreamError = midStreamError;
            this.outputTokens = outputTokens;
            this.tokenIntervalMs = tokenIntervalMs;
            this.supportsCancel = supportsCancel;
            this.emitter = emitter;
            this.sseEmitter = sseEmitter;
            this.detail = new RequestDetail(startedAtMs, model, stream, supportsCancel);
        }
    }

    private static final class RequestDetail {
        final long startedAtMs;
        final String model;
        final boolean stream;
        final boolean supportsCancel;
        volatile Long endedAtMs;
        volatile boolean aborted = false;
        volatile boolean completed = false;
        volatile int generatedTokens = 0;
        volatile int httpStatus = 200;

        RequestDetail(long startedAtMs, String model, boolean stream, boolean supportsCancel) {
            this.startedAtMs = startedAtMs;
            this.model = model;
            this.stream = stream;
            this.supportsCancel = supportsCancel;
        }

        Map<String, Object> toView() {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("startedAtMs", startedAtMs);
            view.put("endedAtMs", endedAtMs);
            view.put("aborted", aborted);
            view.put("completed", completed);
            view.put("generatedTokens", generatedTokens);
            view.put("httpStatus", httpStatus);
            view.put("model", model);
            view.put("stream", stream);
            view.put("supportsCancel", supportsCancel);
            return view;
        }
    }
}
