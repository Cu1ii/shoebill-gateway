package com.shoebill.supplier.internal.service;

import com.shoebill.common.config.ShoebillProperties;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/**
 * 供应商受控 HTTP 发送器：统一管理连接池、超时与重定向策略；请求构造与鉴权由 COLA 扩展点完成。
 */
@Component
public class SupplierControlledHttpInvoker implements DisposableBean {

    private final ExecutorService ioExecutor;
    private final HttpClient httpClient;

    public SupplierControlledHttpInvoker(ShoebillProperties properties) {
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

    @Override
    public void destroy() {
        ioExecutor.shutdownNow();
    }
}
