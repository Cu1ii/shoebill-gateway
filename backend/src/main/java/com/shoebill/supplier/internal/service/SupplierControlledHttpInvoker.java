package com.shoebill.supplier.internal.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.supplier.SupplierModelView;
import com.shoebill.supplier.internal.service.SupplierReadRepository.AccountRecord;
import com.shoebill.supplier.internal.service.SupplierReadRepository.CredentialMaterial;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/**
 * 供应商受控 HTTP 调用器：所有凭证只在 supplier 域内部拼装到 Authorization 头，绝不向外部领域泄露密钥。
 */
@Component
public class SupplierControlledHttpInvoker implements DisposableBean {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final ObjectMapper objectMapper;
    private final ExecutorService ioExecutor;
    private final HttpClient httpClient;

    public SupplierControlledHttpInvoker(ShoebillProperties properties, ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        int threads = (properties.upstream() == null) ? 32 : Math.max(4, properties.upstream().ioExecutorThreads());
        long connectTimeoutMs = (properties.upstream() == null) ? 15_000L : Math.max(1_000L, properties.upstream().connectTimeoutMs());
        AtomicInteger seq = new AtomicInteger(1);
        this.ioExecutor = Executors.newFixedThreadPool(threads, r -> Thread.ofPlatform()
                .daemon(true)
                .name("shoebill-http-client-io-" + seq.getAndIncrement())
                .unstarted(r));
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .executor(ioExecutor)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public CompletableFuture<HttpResponse<Void>> sendRawStream(
            HttpRequest req,
            HttpResponse.BodyHandler<Void> bodyHandler
    ) {
        return httpClient.sendAsync(req, bodyHandler);
    }

    public CompletableFuture<HttpResponse<String>> sendRawNonStream(HttpRequest req) {
        return httpClient.sendAsync(req, HttpResponse.BodyHandlers.ofString());
    }

    public CompletableFuture<HttpResponse<Void>> sendStream(
            ProviderRecord provider,
            SupplierModelView model,
            AccountRecord account,
            CredentialMaterial credential,
            String rawBodyJson,
            HttpResponse.BodyHandler<Void> bodyHandler
    ) {
        HttpRequest req = buildRequest(provider, model, account, credential, rawBodyJson, true);
        return httpClient.sendAsync(req, bodyHandler);
    }

    public CompletableFuture<HttpResponse<String>> sendNonStream(
            ProviderRecord provider,
            SupplierModelView model,
            AccountRecord account,
            CredentialMaterial credential,
            String rawBodyJson
    ) {
        HttpRequest req = buildRequest(provider, model, account, credential, rawBodyJson, false);
        return httpClient.sendAsync(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest buildRequest(
            ProviderRecord provider,
            SupplierModelView model,
            AccountRecord account,
            CredentialMaterial credential,
            String rawBodyJson,
            boolean stream
    ) {
        String rewrittenBody = rewritePayload(rawBodyJson, model.upstreamModel(), stream);
        String baseUrl = provider.baseUrl() == null ? "" : provider.baseUrl().trim();
        while (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        String targetUri = baseUrl + "/chat/completions";
        return HttpRequest.newBuilder()
                .uri(URI.create(targetUri))
                .header("Authorization", "Bearer " + credential.secret())
                .header("Content-Type", "application/json")
                .header("Accept", stream ? "text/event-stream" : "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(rewrittenBody))
                .build();
    }

    private String rewritePayload(String rawBodyJson, String upstreamModel, boolean stream) {
        try {
            Map<String, Object> map = objectMapper.readValue(rawBodyJson, MAP_TYPE);
            Map<String, Object> rewritten = new LinkedHashMap<>(map);
            rewritten.put("model", upstreamModel);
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
            return objectMapper.writeValueAsString(rewritten);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed rewriting upstream request payload", ex);
        }
    }

    @Override
    public void destroy() {
        ioExecutor.shutdownNow();
    }
}
