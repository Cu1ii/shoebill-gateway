package com.shoebill.inference.internal.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.inference.internal.service.PendingRequestRegistry;
import com.shoebill.ratelimiter.dto.PolicyParams;
import com.shoebill.ratelimiter.api.RateLimiterFacade;
import com.shoebill.ratelimiter.api.RateLimiterModuleFactory;
import com.shoebill.ratelimiter.dto.RateLimiterRuntimeConfig;
import com.shoebill.ratelimiter.api.ServiceQpsGuard;
import com.shoebill.reporter.api.ShoebillReporter;
import com.shoebill.resourcegroup.dto.GroupModelPolicyView;
import com.shoebill.resourcegroup.api.ResourceGroupApi;
import com.shoebill.settings.api.SettingsApi;
import com.shoebill.settings.dto.SettingsUpdatedEvent;
import com.shoebill.supplier.api.SupplierCatalogApi;
import com.shoebill.supplier.dto.SupplierModelView;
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

/**
 * 推理模块核心装配配置：声明服务级 QPS 防护器、准入/流式写出/队列心跳线程池，并组装限流门面。
 * <p>与 {@code ratelimiter} 的边界：本类负责把实例 ID、内网回调令牌（internalToken）、Redis 租约参数、
 * 上游 429 降速参数及 RocketMQ 等待队列参数封装为运行配置并创建 {@link RateLimiterFacade}，
 * 排队、租约、并发与 RPM/TPM 记账由限流模块维护；本类仅提供策略查询回调、排队指标上报回调
 * （{@code ShoebillReporter}）以及本地活跃排队 Lite Topic 快照（{@link PendingRequestRegistry}）。</p>
 * <p>与 {@code supplier} 的边界：策略查询先经 {@link SupplierCatalogApi} 校验模型存在且状态为 {@code active}，
 * 读取模型默认用户并发与总并发，再结合 {@link ResourceGroupApi} 的资源组模型策略与 {@link SettingsApi}
 * 的饥饿保护时长生成 {@link PolicyParams}；模型目录只提供静态/配置视图，实际准入与上游调用由推理服务层执行。</p>
 * <p>同时持有 {@link ServiceQpsGuard} 引用并监听 {@link SettingsUpdatedEvent}，实现服务级 QPS 阈值动态热更新。</p>
 */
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

    /**
     * 汇总 supplier 模型目录、resourcegroup 分组策略与 settings 饥饿保护参数；
     * 模型非 active 或分组未配置该模型策略时返回 {@code null}，交由限流模块按无策略处理。
     */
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
