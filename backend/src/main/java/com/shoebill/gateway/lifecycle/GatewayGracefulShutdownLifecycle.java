package com.shoebill.gateway.lifecycle;

import com.shoebill.gateway.config.ShoebillProperties;
import com.shoebill.gateway.proxy.PendingRequest;
import com.shoebill.gateway.proxy.PendingRequest.LocalState;
import com.shoebill.gateway.proxy.PendingRequestRegistry;
import com.shoebill.ratelimiter.RateLimiterFacade;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Coordinates ordered graceful shutdown before UsageRecordWriter drains:
 * 1. Stop pulling new wait queue messages (closeWaitConsumer)
 * 2. Cancel locally QUEUED tickets
 * 3. Abort/drain in-flight upstream requests
 * 4. Stop LeaseHeartbeat & MQ producer only after active leases settle
 * 5. UsageRecordWriter drains last (phase = MIN_VALUE + 100)
 */
@Component
public class GatewayGracefulShutdownLifecycle implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(GatewayGracefulShutdownLifecycle.class);

    private final RateLimiterFacade rateLimiterFacade;
    private final PendingRequestRegistry pendingRequestRegistry;
    private final ShoebillProperties properties;
    private volatile boolean running;

    public GatewayGracefulShutdownLifecycle(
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
            log.info("GatewayGracefulShutdownLifecycle stopping wait consumer and active requests...");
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
            log.error("Error during graceful shutdown sequence", ex);
        } finally {
            callback.run();
        }
    }

    @Override
    public void stop() {
        stop(() -> {
        });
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
