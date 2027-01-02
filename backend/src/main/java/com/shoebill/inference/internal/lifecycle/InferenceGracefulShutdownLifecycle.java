package com.shoebill.inference.internal.lifecycle;

import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.inference.internal.service.PendingRequest;
import com.shoebill.inference.internal.service.PendingRequest.LocalState;
import com.shoebill.inference.internal.service.PendingRequestRegistry;
import com.shoebill.ratelimiter.api.RateLimiterFacade;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * 推理模块优雅停机生命周期：在容器关闭阶段有序排空或终止排队与运行中的推理请求，并关闭限流后台资源。
 * <p>停机顺序严格为：先标记停止运行并调用 {@link RateLimiterFacade#closeWaitConsumer()} 关闭等待队列消费者
 * 与订阅，阻断新的排队唤醒；随后遍历活跃请求快照，对 {@code QUEUED} 请求触发排队取消、对 {@code RUNNING}
 * 请求触发非强制停机中止；接着在有限宽限窗口内轮询等待活跃请求清零；超时后仍存活的请求统一强制中止，
 * 最后调用 {@link RateLimiterFacade#shutdown(Duration)} 停止租约心跳并关闭 MQ 资源，在 {@code finally} 中
 * 执行 {@code callback.run()} 放行 Spring 后续关闭流程。</p>
 * <p>{@link #getPhase()} 返回极低相位值（{@code Integer.MIN_VALUE + 1000}），按 Spring SmartLifecycle
 * 高相位先停的顺序，本组件排在常规高相位组件之后执行停机收尾。</p>
 */
@Component
public class InferenceGracefulShutdownLifecycle implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(InferenceGracefulShutdownLifecycle.class);

    private final RateLimiterFacade rateLimiterFacade;
    private final PendingRequestRegistry pendingRequestRegistry;
    private final ShoebillProperties properties;
    private volatile boolean running;

    public InferenceGracefulShutdownLifecycle(
            RateLimiterFacade rateLimiterFacade,
            PendingRequestRegistry pendingRequestRegistry,
            ShoebillProperties properties
    ) {
        this.rateLimiterFacade = rateLimiterFacade;
        this.pendingRequestRegistry = pendingRequestRegistry;
        this.properties = properties;
    }

    @Override
    public void start() {
        this.running = true;
    }

    /**
     * 执行优雅停机：关消费者 → 取消排队/非强制中止运行请求 → 限时等待 → 强制中止残余请求 → 关闭限流器，
     * 任何异常均被捕获记录，确保 {@code callback} 必定执行。
     */
    @Override
    public void stop(Runnable callback) {
        try {
            running = false;
            log.info("InferenceGracefulShutdownLifecycle stopping wait consumer and active requests...");
            rateLimiterFacade.closeWaitConsumer();

            for (PendingRequest pr : pendingRequestRegistry.snapshotAllActive()) {
                if (pr.currentState() == LocalState.QUEUED) {
                    pr.triggerQueuedCancel();
                } else if (pr.currentState() == LocalState.RUNNING) {
                    pr.triggerShutdownAbort(false);
                }
            }

            long budgetSec = Math.max(2L, properties.recordWriter().gracefulShutdownSeconds());
            long waitDeadlineMs = System.currentTimeMillis() + Math.min(5000L, budgetSec * 500L);
            while (System.currentTimeMillis() < waitDeadlineMs
                    && !pendingRequestRegistry.snapshotAllActive().isEmpty()) {
                Thread.sleep(100L);
            }
            for (PendingRequest pr : pendingRequestRegistry.snapshotAllActive()) {
                pr.triggerShutdownAbort(true);
            }
            rateLimiterFacade.shutdown(Duration.ofSeconds(budgetSec));
        } catch (Exception ex) {
            log.error("Error during inference graceful shutdown", ex);
        } finally {
            callback.run();
        }
    }

    @Override
    public void stop() {
        stop(() -> {});
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return Integer.MIN_VALUE + 1000;
    }
}
