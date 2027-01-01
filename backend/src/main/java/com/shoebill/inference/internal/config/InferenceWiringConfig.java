package com.shoebill.inference.internal.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.inference.internal.service.PendingRequestRegistry;
import com.shoebill.ratelimiter.PolicyParams;
import com.shoebill.ratelimiter.RateLimiterFacade;
import com.shoebill.ratelimiter.RateLimiterModuleFactory;
import com.shoebill.ratelimiter.RateLimiterRuntimeConfig;
import com.shoebill.ratelimiter.ServiceQpsGuard;
import com.shoebill.reporter.ShoebillReporter;
import com.shoebill.resourcegroup.GroupModelPolicyView;
import com.shoebill.resourcegroup.ResourceGroupApi;
import com.shoebill.settings.SettingsApi;
import com.shoebill.settings.SettingsUpdatedEvent;
import com.shoebill.supplier.SupplierCatalogApi;
import com.shoebill.supplier.SupplierModelView;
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
import org.springframework.context.event.EventListener;

@Configuration
public class InferenceWiringConfig {

    private volatile ServiceQpsGuard qpsGuardRef;

    @Bean
    public ServiceQpsGuard serviceQpsGuard(ShoebillProperties properties) {
        ServiceQpsGuard guard = new ServiceQpsGuard(properties.ratelimiter().defaultServiceQps());
        this.qpsGuardRef = guard;
        return guard;
    }

    @EventListener
    public void onSettingsUpdated(SettingsUpdatedEvent event) {
        ServiceQpsGuard guard = this.qpsGuardRef;
        if (guard != null && event != null && event.snapshot() != null) {
            guard.updateQps(event.snapshot().serviceQpsLimit());
        }
    }

    @Bean(destroyMethod = "shutdownNow")
    public ExecutorService admissionExecutor(ShoebillProperties props) {
        int size = props.scheduler().admissionPoolSize();
        return new ThreadPoolExecutor(
                size, size, 60L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(10_000),
                namedPlatformFactory("shoebill-admission-", false),
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    @Bean(destroyMethod = "shutdownNow")
    public ExecutorService streamWriterExecutor(ShoebillProperties props) {
        int size = props.upstream().streamWriterThreads();
        return new ThreadPoolExecutor(
                size, size, 60L, TimeUnit.SECONDS,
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

    @Bean
    public RateLimiterFacade rateLimiterFacade(
            ShoebillProperties props,
            RedissonClient redissonClient,
            ResourceGroupApi resourceGroupApi,
            SupplierCatalogApi supplierCatalogApi,
            SettingsApi settingsApi,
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
                mq.liteSelective(),
                mq.idleUnsubscribeSeconds()
        );
        return RateLimiterModuleFactory.create(
                runtimeConfig,
                redissonClient,
                (userId, groupId, modelId) -> lookupPolicy(
                        resourceGroupApi, supplierCatalogApi, settingsApi, groupId, modelId),
                reporter::recordQueueEnqueued,
                pendingRequestRegistry::activeQueuedLiteTopics,
                objectMapper
        );
    }

    private static PolicyParams lookupPolicy(
            ResourceGroupApi resourceGroupApi,
            SupplierCatalogApi supplierCatalogApi,
            SettingsApi settingsApi,
            long groupId,
            long modelId
    ) {
        SupplierModelView model = supplierCatalogApi.findByModelId(modelId).orElse(null);
        if (model == null || !"active".equals(model.status())) {
            return null;
        }
        GroupModelPolicyView gm = resourceGroupApi.getGroupModelPolicy(groupId, modelId).orElse(null);
        if (gm == null) {
            return null;
        }
        long userConc = gm.userConcurrencyLimit() > 0L ? gm.userConcurrencyLimit() : model.defaultUserConcurrency();
        long starvationMs = Math.max(1L, settingsApi.current().starvationProtectSeconds()) * 1000L;
        return new PolicyParams(
                userConc,
                model.totalConcurrency(),
                gm.capacityPercent(),
                gm.groupRpm(),
                gm.groupTpm(),
                starvationMs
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
