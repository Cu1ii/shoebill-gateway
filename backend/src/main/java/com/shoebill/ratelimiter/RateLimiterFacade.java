package com.shoebill.ratelimiter;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import org.apache.rocketmq.client.apis.ClientException;

public interface RateLimiterFacade {
    AcquireDecision acquireOrEnqueue(AcquireCommand command);

    AcquireDecision acquireOrEnqueueWithPublish(AcquireCommand command, String modelCode, String groupName)
            throws ClientException;

    CancelResult cancelTicket(String requestId, String targetState);

    void releaseAndSettle(LeaseHandle lease, long actualTokens);

    void promoteToFormalLease(LeaseHandle lease);

    int renewLeases(List<LeaseHandle> activeLeases);

    BigDecimal reportUpstream429(long modelId);

    QuotaResult quota(QuotaCommand command);

    void shutdown(Duration timeout);

    default void registerFormalLease(LeaseHandle lease) {
    }

    default void unregisterFormalLease(String requestId) {
    }

    default void sendQuotaSyncMessage(String messageGroup, String jsonBody) throws ClientException {
    }

    default BigDecimal readCurrentDownscaleFactor(long modelId) {
        return new BigDecimal("1.000000");
    }

    default long readGroupActiveConcurrency(long groupId, long modelId) {
        return 0L;
    }

    default long readUserActiveConcurrency(long userId, long groupId, long modelId) {
        return 0L;
    }

    default long readUserQueuedCount(long userId) {
        return 0L;
    }

    default String readStarvationHolder(long groupId, long modelId) {
        return null;
    }

    default boolean pingRedis() {
        return true;
    }

    default void reconcileActiveLiteTopics(List<String> localQueuedLiteTopics) {
    }

    default void closeWaitConsumer() {
    }

    default void stopHeartbeat() {
    }
}
