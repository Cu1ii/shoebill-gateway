package com.shoebill.ratelimiter.internal;

import com.shoebill.ratelimiter.dto.AcquireCommand;
import com.shoebill.ratelimiter.dto.AcquireDecision;
import com.shoebill.ratelimiter.dto.CancelResult;
import com.shoebill.ratelimiter.dto.LeaseHandle;
import com.shoebill.ratelimiter.api.RateLimiterFacade;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.stereotype.Component;

/**
 * Day 1 morning placeholder so Spring Modulith and Gateway wiring stay testable before Lua/MQ implementations land.
 */
@Component
@ConditionalOnMissingBean(RateLimiterFacade.class)
class NoopRateLimiterFacade implements RateLimiterFacade {

    @Override
    public AcquireDecision acquireOrEnqueue(AcquireCommand command) {
        return new AcquireDecision(
                "DIRECT_GRANTED",
                "none",
                null,
                new LeaseHandle(command.requestId(), command.userId(), command.groupId(),
                        command.modelId(), command.estTokens(), command.groupTpm())
        );
    }

    @Override
    public AcquireDecision acquireOrEnqueueWithPublish(AcquireCommand command, String modelCode, String groupName) {
        return acquireOrEnqueue(command);
    }

    @Override
    public CancelResult cancelTicket(String requestId, String targetState) {
        return new CancelResult("CANCELLED_IN_QUEUE", targetState);
    }

    @Override
    public void releaseAndSettle(LeaseHandle lease, long actualTokens) {
    }

    @Override
    public void promoteToFormalLease(LeaseHandle lease) {
    }

    @Override
    public int renewLeases(List<LeaseHandle> activeLeases) {
        return activeLeases == null ? 0 : activeLeases.size();
    }

    @Override
    public BigDecimal reportUpstream429(long modelId) {
        return new BigDecimal("1.00");
    }

    @Override
    public void shutdown(Duration timeout) {
    }
}
