package com.shoebill.inference.internal.lifecycle;

import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.inference.internal.service.PendingRequest;
import com.shoebill.inference.internal.service.PendingRequest.LocalState;
import com.shoebill.inference.internal.service.PendingRequestRegistry;
import com.shoebill.ratelimiter.RateLimiterFacade;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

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
