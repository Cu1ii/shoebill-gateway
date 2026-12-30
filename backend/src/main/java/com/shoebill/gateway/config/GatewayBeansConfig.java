package com.shoebill.gateway.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.gateway.proxy.PendingRequestRegistry;
import com.shoebill.gateway.snapshot.ConfigSnapshotStore;
import com.shoebill.ratelimiter.RateLimiterFacade;
import com.shoebill.ratelimiter.RateLimiterModuleFactory;
import com.shoebill.ratelimiter.RateLimiterRuntimeConfig;
import com.shoebill.reporter.ReporterModuleFactory;
import com.shoebill.reporter.ShoebillReporter;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.rocketmq.client.apis.ClientException;
import org.redisson.api.RedissonClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
public class GatewayBeansConfig {

    @Bean
    public ShoebillReporter shoebillReporter(MeterRegistry meterRegistry, ShoebillProperties properties) {
        return ReporterModuleFactory.create(meterRegistry, properties.instance().id());
    }

    @Bean(destroyMethod = "shutdownNow")
    public ExecutorService admissionExecutor(ShoebillProperties props) {
        int size = props.scheduler().admissionPoolSize();
        return new ThreadPoolExecutor(
                size,
                size,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(10_000),
                namedPlatformFactory("shoebill-admission-", false),
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    @Bean(destroyMethod = "shutdownNow")
    public ExecutorService upstreamIoExecutor(ShoebillProperties props) {
        return Executors.newFixedThreadPool(
                props.upstream().ioExecutorThreads(),
                namedPlatformFactory("shoebill-http-client-io-", true)
        );
    }

    @Bean(destroyMethod = "shutdownNow")
    public ExecutorService streamWriterExecutor(ShoebillProperties props) {
        int size = props.upstream().streamWriterThreads();
        return new ThreadPoolExecutor(
                size,
                size,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(20_000),
                namedPlatformFactory("shoebill-stream-writer-", true),
                new ThreadPoolExecutor.CallerRunsPolicy()
        );
    }

    @Bean(destroyMethod = "shutdownNow")
    public ScheduledExecutorService queueHeartbeatScheduler(ShoebillProperties props) {
        return Executors.newScheduledThreadPool(
                props.scheduler().heartbeatPoolSize(),
                namedPlatformFactory("shoebill-queue-hb-", true)
        );
    }

    @Bean(destroyMethod = "shutdownNow")
    public ExecutorService quotaSyncExecutor() {
        return new ThreadPoolExecutor(
                4,
                8,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(20_000),
                namedPlatformFactory("shoebill-quota-deduct-", true),
                new ThreadPoolExecutor.CallerRunsPolicy()
        );
    }

    @Bean
    public HttpClient upstreamHttpClient(
            ShoebillProperties props,
            ExecutorService upstreamIoExecutor
    ) {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(props.upstream().connectTimeoutMs()))
                .executor(upstreamIoExecutor)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Bean
    public RateLimiterFacade rateLimiterFacade(
            ShoebillProperties props,
            RedissonClient redissonClient,
            ConfigSnapshotStore snapshotStore,
            ShoebillReporter reporter,
            PendingRequestRegistry pendingRequestRegistry,
            ObjectMapper objectMapper
    ) throws ClientException {
        ShoebillProperties.Redis r = props.redis();
        ShoebillProperties.Ratelimiter rl = props.ratelimiter();
        ShoebillProperties.Rocketmq mq = props.rocketmq();
        RateLimiterRuntimeConfig runtimeConfig = new RateLimiterRuntimeConfig(
                props.instance().id(),
                props.security().internalToken(),
                r.leaseTtlMs(),
                r.handoffLeaseMs(),
                r.heartbeatIntervalMs(),
                rl.upstream429CooldownMs(),
                rl.upstream429Factor(),
                rl.upstream429MinFactor(),
                rl.upstream429RecoverAfterMs(),
                rl.upstream429RecoverStep(),
                props.pubsub().liteActiveChannel(),
                mq.endpoints(),
                mq.accessKey(),
                mq.secretKey(),
                mq.enableSsl(),
                mq.waitTopic(),
                mq.waitTag(),
                mq.waitConsumerGroup(),
                mq.quotaTopic(),
                mq.quotaTag(),
                mq.liteSelective(),
                mq.idleUnsubscribeSeconds()
        );
        return RateLimiterModuleFactory.create(
                runtimeConfig,
                redissonClient,
                snapshotStore::lookupPolicy,
                reporter::recordQueueEnqueued,
                pendingRequestRegistry::activeQueuedLiteTopics,
                objectMapper
        );
    }

    private static ThreadFactory namedPlatformFactory(String prefix, boolean daemon) {
        AtomicInteger seq = new AtomicInteger(1);
        return r -> Thread.ofPlatform()
                .daemon(daemon)
                .name(prefix + seq.getAndIncrement())
                .unstarted(r);
    }
}
