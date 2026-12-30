package com.shoebill.ratelimiter.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.ratelimiter.LeaseHandle;
import com.shoebill.ratelimiter.PolicyLookup;
import com.shoebill.ratelimiter.PolicyParams;
import com.shoebill.ratelimiter.RateLimiterRuntimeConfig;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.apache.rocketmq.client.apis.ClientException;
import org.apache.rocketmq.client.apis.consumer.ConsumeResult;
import org.apache.rocketmq.client.apis.consumer.ConsumeResultSuspend;
import org.apache.rocketmq.client.apis.consumer.LitePushConsumer;
import org.apache.rocketmq.client.apis.message.MessageView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class WaitQueueConsumer {

    private static final Logger log = LoggerFactory.getLogger(WaitQueueConsumer.class);

    private final RateLimiterRuntimeConfig config;
    private final RocketMqSupport mqSupport;
    private final LuaScriptExecutor luaExecutor;
    private final GrantCallbackClient callbackClient;
    private final LiteSubscriptionManager subscriptionManager;
    private final PolicyLookup policyLookup;
    private final ObjectMapper objectMapper;
    private volatile LitePushConsumer consumer;

    WaitQueueConsumer(
            RateLimiterRuntimeConfig config,
            RocketMqSupport mqSupport,
            LuaScriptExecutor luaExecutor,
            GrantCallbackClient callbackClient,
            LiteSubscriptionManager subscriptionManager,
            PolicyLookup policyLookup,
            ObjectMapper objectMapper
    ) {
        this.config = config;
        this.mqSupport = mqSupport;
        this.luaExecutor = luaExecutor;
        this.callbackClient = callbackClient;
        this.subscriptionManager = subscriptionManager;
        this.policyLookup = policyLookup;
        this.objectMapper = objectMapper;
    }

    LitePushConsumer start() throws ClientException {
        LitePushConsumer built = mqSupport.provider().newLitePushConsumerBuilder()
                .setClientConfiguration(mqSupport.clientConfig())
                .setConsumerGroup(config.waitConsumerGroup())
                .bindTopic(config.waitTopic())
                .setConsumptionThreadCount(64)
                .setEnableFifoConsumeAccelerator(false)
                .setMessageListener(this::onMessage)
                .build();
        this.consumer = built;
        log.info("Started LitePushConsumer on topic={}, group={}", config.waitTopic(), config.waitConsumerGroup());
        return built;
    }

    private ConsumeResult onMessage(MessageView view) {
        view.getLiteTopic().ifPresent(subscriptionManager::markActivity);

        JsonNode payload;
        try {
            byte[] bytes = new byte[view.getBody().remaining()];
            view.getBody().duplicate().get(bytes);
            payload = objectMapper.readTree(new String(bytes, StandardCharsets.UTF_8));
        } catch (Exception ex) {
            log.warn("Dropping malformed wait queue message {}", view.getMessageId(), ex);
            return ConsumeResult.SUCCESS;
        }

        String requestId = payload.path("requestId").asText("");
        long userId = payload.path("userId").asLong(-1L);
        long groupId = payload.path("groupId").asLong(-1L);
        long modelId = payload.path("modelId").asLong(-1L);
        long estTokens = payload.path("estTokens").asLong(0L);
        long snapshotGroupTpm = payload.path("groupTpm").asLong(0L);
        if (requestId.isBlank() || userId <= 0L || groupId <= 0L || modelId <= 0L) {
            log.warn("Dropping invalid wait queue payload fields: {}", view.getMessageId());
            return ConsumeResult.SUCCESS;
        }

        PolicyParams policy = policyLookup.lookup(userId, groupId, modelId);
        if (policy == null) {
            log.info("Policy absent for request {}, cancelling queued ticket", requestId);
            cancelStaleTicketQuietly(requestId, userId, groupId, modelId);
            return ConsumeResult.SUCCESS;
        }

        List<Object> keys = List.of(
                RedisKeys.ticket(requestId),
                RedisKeys.userConc(userId, groupId, modelId),
                RedisKeys.groupConc(groupId, modelId),
                RedisKeys.waitersUser(userId),
                RedisKeys.pubWaiters(groupId, modelId),
                RedisKeys.reserve(groupId, modelId),
                RedisKeys.rpm(groupId, modelId),
                RedisKeys.tpm(groupId, modelId),
                RedisKeys.downscale(modelId)
        );
        List<Object> res;
        try {
            res = luaExecutor.evalMulti(
                    LuaScriptExecutor.GRANT_QUEUED,
                    keys,
                    requestId,
                    String.valueOf(policy.userConcLimit()),
                    String.valueOf(policy.totalModelConc()),
                    policy.groupPercent().toPlainString(),
                    String.valueOf(policy.groupRpm()),
                    String.valueOf(policy.groupTpm()),
                    String.valueOf(policy.starvationThresholdMs()),
                    String.valueOf(config.handoffLeaseMs())
            );
        } catch (Exception ex) {
            log.error("Redis error during grant_queued for request {}, suspending 500ms", requestId, ex);
            return ConsumeResultSuspend.of(Duration.ofMillis(500));
        }

        if (res == null || res.isEmpty()) {
            return ConsumeResultSuspend.of(Duration.ofMillis(250));
        }
        String code = String.valueOf(res.get(0));
        return switch (code) {
            case "DROP_ACK", "EXPIRED_ACK" -> ConsumeResult.SUCCESS;
            case "SUSPEND_USER_CONC" -> ConsumeResultSuspend.of(Duration.ofMillis(300));
            case "SUSPEND_RESERVED" -> ConsumeResultSuspend.of(Duration.ofMillis(200));
            case "SUSPEND_GROUP_CAP" -> {
                long ms = res.size() > 2 && res.get(2) instanceof Number n ? n.longValue() : 250L;
                yield ConsumeResultSuspend.of(Duration.ofMillis(Math.max(50L, ms)));
            }
            case "GRANTED" -> {
                String ingressUrl = res.size() > 1 && res.get(1) != null ? String.valueOf(res.get(1)) : "";
                boolean accepted = callbackClient.confirmGrant(ingressUrl, requestId);
                if (!accepted) {
                    rollbackGranted(requestId, userId, groupId, modelId, estTokens, snapshotGroupTpm);
                }
                yield ConsumeResult.SUCCESS;
            }
            default -> {
                log.warn("Unknown grant_queued result code {} for request {}", code, requestId);
                yield ConsumeResultSuspend.of(Duration.ofMillis(250));
            }
        };
    }

    private void rollbackGranted(
            String requestId,
            long userId,
            long groupId,
            long modelId,
            long estTokens,
            long snapshotGroupTpm
    ) {
        try {
            List<Object> keys = List.of(
                    RedisKeys.userConc(userId, groupId, modelId),
                    RedisKeys.groupConc(groupId, modelId),
                    RedisKeys.tpm(groupId, modelId),
                    RedisKeys.settleGuard(requestId),
                    RedisKeys.ticket(requestId)
            );
            luaExecutor.evalMulti(
                    LuaScriptExecutor.RELEASE_AND_SETTLE,
                    keys,
                    requestId,
                    String.valueOf(snapshotGroupTpm),
                    String.valueOf(estTokens),
                    "0"
            );
        } catch (Exception ex) {
            log.error("Failed rolling back granted handoff for request {}; 15s handoff lease will expire", requestId, ex);
        }
    }

    private void cancelStaleTicketQuietly(String requestId, long userId, long groupId, long modelId) {
        try {
            List<Object> keys = List.of(
                    RedisKeys.ticket(requestId),
                    RedisKeys.waitersUser(userId),
                    RedisKeys.pubWaiters(groupId, modelId),
                    RedisKeys.reserve(groupId, modelId)
            );
            luaExecutor.evalMulti(LuaScriptExecutor.CANCEL_TICKET, keys, requestId, "CANCELLED");
        } catch (Exception ex) {
            log.warn("Failed cancelling stale ticket {}", requestId, ex);
        }
    }

    void close() {
        LitePushConsumer c = this.consumer;
        if (c != null) {
            try {
                c.close();
            } catch (Exception ex) {
                log.warn("Failed closing LitePushConsumer cleanly", ex);
            }
        }
    }
}
