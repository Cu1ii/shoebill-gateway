package com.shoebill.ratelimiter.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.ratelimiter.AcquireCommand;
import com.shoebill.ratelimiter.AcquireDecision;
import com.shoebill.ratelimiter.CancelResult;
import com.shoebill.ratelimiter.CapacityMath;
import com.shoebill.ratelimiter.LeaseHandle;
import com.shoebill.ratelimiter.PolicyLookup;
import com.shoebill.ratelimiter.QuotaCommand;
import com.shoebill.ratelimiter.QuotaResult;
import com.shoebill.ratelimiter.RateLimitMetricsSink;
import com.shoebill.ratelimiter.RateLimiterFacade;
import com.shoebill.ratelimiter.RateLimiterRuntimeConfig;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.rocketmq.client.apis.ClientException;
import org.apache.rocketmq.client.apis.consumer.LitePushConsumer;
import org.redisson.api.RMap;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class RedissonRateLimiterFacade implements RateLimiterFacade {

    private static final Logger log = LoggerFactory.getLogger(RedissonRateLimiterFacade.class);

    private final RateLimiterRuntimeConfig config;
    private final RedissonClient redissonClient;
    private final LuaScriptExecutor luaExecutor;
    private final RocketMqSupport mqSupport;
    private final LiteSubscriptionManager subscriptionManager;
    private final LeaseHeartbeat leaseHeartbeat;
    private final WaitQueueConsumer waitQueueConsumer;
    private final RateLimitMetricsSink metricsSink;
    private final ObjectMapper objectMapper;

    public RedissonRateLimiterFacade(
            RateLimiterRuntimeConfig config,
            RedissonClient redissonClient,
            PolicyLookup policyLookup,
            RateLimitMetricsSink metricsSink,
            Supplier<Set<String>> localActiveTopicSupplier,
            ObjectMapper objectMapper
    ) throws ClientException {
        this.config = config;
        this.redissonClient = redissonClient;
        this.objectMapper = objectMapper;
        this.metricsSink = metricsSink;
        this.luaExecutor = new LuaScriptExecutor(redissonClient);
        this.luaExecutor.preloadAllQuietly();
        this.mqSupport = new RocketMqSupport(config);
        this.subscriptionManager = new LiteSubscriptionManager(
                config.liteSelective(),
                config.idleUnsubscribeSeconds(),
                redissonClient,
                config.liteActiveChannel(),
                objectMapper
        );
        GrantCallbackClient callbackClient = new GrantCallbackClient(
                config.internalToken(),
                config.leaseTtlMs(),
                objectMapper
        );
        this.leaseHeartbeat = new LeaseHeartbeat(
                luaExecutor,
                config.leaseTtlMs(),
                config.heartbeatIntervalMs()
        );
        this.waitQueueConsumer = new WaitQueueConsumer(
                config,
                mqSupport,
                luaExecutor,
                callbackClient,
                subscriptionManager,
                policyLookup,
                objectMapper
        );
        LitePushConsumer consumer = this.waitQueueConsumer.start();
        this.subscriptionManager.start(consumer, localActiveTopicSupplier);
        this.leaseHeartbeat.start();
    }

    @Override
    public AcquireDecision acquireOrEnqueue(AcquireCommand cmd) {
        List<Object> keys = List.of(
                RedisKeys.userConc(cmd.userId(), cmd.groupId(), cmd.modelId()),
                RedisKeys.groupConc(cmd.groupId(), cmd.modelId()),
                RedisKeys.waitersUser(cmd.userId()),
                RedisKeys.pubWaiters(cmd.groupId(), cmd.modelId()),
                RedisKeys.reserve(cmd.groupId(), cmd.modelId()),
                RedisKeys.rpm(cmd.groupId(), cmd.modelId()),
                RedisKeys.tpm(cmd.groupId(), cmd.modelId()),
                RedisKeys.downscale(cmd.modelId()),
                RedisKeys.ticket(cmd.requestId())
        );
        List<Object> res = luaExecutor.evalMulti(
                LuaScriptExecutor.ACQUIRE_OR_ENQUEUE,
                keys,
                cmd.requestId(),
                String.valueOf(cmd.userId()),
                String.valueOf(cmd.groupId()),
                String.valueOf(cmd.modelId()),
                String.valueOf(cmd.estTokens()),
                String.valueOf(cmd.userConcLimit()),
                String.valueOf(cmd.totalModelConc()),
                cmd.groupPercent().toPlainString(),
                String.valueOf(cmd.groupRpm()),
                String.valueOf(cmd.groupTpm()),
                String.valueOf(cmd.userQueueLimit()),
                String.valueOf(cmd.maxWaitSeconds()),
                cmd.ingressUrl(),
                "0"
        );
        String decision = String.valueOf(res.get(0));
        String arg2 = res.size() > 1 && res.get(1) != null ? String.valueOf(res.get(1)) : "none";
        String arg4 = res.size() > 3 && res.get(3) != null ? String.valueOf(res.get(3)) : "none";
        LeaseHandle lease = new LeaseHandle(
                cmd.requestId(),
                cmd.userId(),
                cmd.groupId(),
                cmd.modelId(),
                cmd.estTokens(),
                cmd.groupTpm()
        );
        return switch (decision) {
            case "DIRECT_GRANTED" -> new AcquireDecision("DIRECT_GRANTED", "none", null, lease);
            case "ENQUEUED" -> new AcquireDecision("ENQUEUED", arg2, null, lease);
            case "REJECT_SINGLE_OVER_TPM" -> new AcquireDecision("REJECT_SINGLE_OVER_TPM", arg4, "200002", lease);
            case "REJECT_QUEUE_FULL" -> new AcquireDecision("REJECT_QUEUE_FULL", arg4, "200003", lease);
            default -> new AcquireDecision(decision, arg2, null, lease);
        };
    }

    @Override
    public AcquireDecision acquireOrEnqueueWithPublish(AcquireCommand cmd, String modelCode, String groupName)
            throws ClientException {
        AcquireDecision decision = acquireOrEnqueue(cmd);
        if (!"ENQUEUED".equals(decision.decision())) {
            return decision;
        }
        String liteTopic = RedisKeys.liteTopic(cmd.groupId(), cmd.modelId(), cmd.userId());
        long nowMs = System.currentTimeMillis();
        long deadlineMs = nowMs + cmd.maxWaitSeconds() * 1000L;
        String jsonBody;
        try {
            jsonBody = objectMapper.writeValueAsString(Map.of(
                    "requestId", cmd.requestId(),
                    "userId", cmd.userId(),
                    "groupId", cmd.groupId(),
                    "modelId", cmd.modelId(),
                    "estTokens", cmd.estTokens(),
                    "groupTpm", cmd.groupTpm(),
                    "enqueuedAtMs", nowMs,
                    "deadlineMs", deadlineMs
            ));
        } catch (Exception ex) {
            throw new IllegalStateException("Failed serializing wait message", ex);
        }

        try {
            if (config.liteSelective()) {
                subscriptionManager.ensureSubscribed(liteTopic);
            }
            mqSupport.sendLite(config.waitTopic(), liteTopic, config.waitTag(), jsonBody);
        } catch (ClientException mqEx) {
            try {
                cancelTicket(cmd.requestId(), "CANCELLED");
            } catch (Exception rollbackEx) {
                log.error("Failed cancelling ticket {} after RocketMQ send error", cmd.requestId(), rollbackEx);
            }
            throw mqEx;
        }

        subscriptionManager.broadcastLiteActiveAsync(liteTopic, cmd.groupId(), cmd.modelId(), cmd.userId(), deadlineMs + 5000L);
        if (metricsSink != null) {
            metricsSink.onQueueEnqueued(modelCode, groupName, decision.triggerCondition());
        }
        return decision;
    }

    @Override
    public CancelResult cancelTicket(String requestId, String targetState) {
        RMap<String, String> ticketMap = redissonClient.getMap(RedisKeys.ticket(requestId), StringCodec.INSTANCE);
        Map<String, String> fields = ticketMap.getAll(Set.of("user_id", "group_id", "model_id"));
        String uStr = fields.get("user_id");
        String gStr = fields.get("group_id");
        String mStr = fields.get("model_id");
        if (uStr == null || gStr == null || mStr == null) {
            return new CancelResult("ALREADY_GRANTED", "MISSING");
        }
        long userId = Long.parseLong(uStr);
        long groupId = Long.parseLong(gStr);
        long modelId = Long.parseLong(mStr);
        List<Object> keys = List.of(
                RedisKeys.ticket(requestId),
                RedisKeys.waitersUser(userId),
                RedisKeys.pubWaiters(groupId, modelId),
                RedisKeys.reserve(groupId, modelId)
        );
        List<Object> res = luaExecutor.evalMulti(LuaScriptExecutor.CANCEL_TICKET, keys, requestId, targetState);
        String code = res.isEmpty() ? "ALREADY_GRANTED" : String.valueOf(res.get(0));
        String state = res.size() > 1 ? String.valueOf(res.get(1)) : targetState;
        return new CancelResult(code, state);
    }

    @Override
    public void releaseAndSettle(LeaseHandle lease, long actualTokens) {
        leaseHeartbeat.unregister(lease.requestId());
        List<Object> keys = List.of(
                RedisKeys.userConc(lease.userId(), lease.groupId(), lease.modelId()),
                RedisKeys.groupConc(lease.groupId(), lease.modelId()),
                RedisKeys.tpm(lease.groupId(), lease.modelId()),
                RedisKeys.settleGuard(lease.requestId()),
                RedisKeys.ticket(lease.requestId())
        );
        luaExecutor.evalMulti(
                LuaScriptExecutor.RELEASE_AND_SETTLE,
                keys,
                lease.requestId(),
                String.valueOf(lease.groupTpm()),
                String.valueOf(lease.estTokens()),
                String.valueOf(Math.max(0L, actualTokens))
        );
    }

    @Override
    public void promoteToFormalLease(LeaseHandle lease) {
        renewLeases(List.of(lease));
        leaseHeartbeat.register(lease);
    }

    @Override
    public int renewLeases(List<LeaseHandle> activeLeases) {
        return leaseHeartbeat.renewBatch(activeLeases);
    }

    @Override
    public BigDecimal reportUpstream429(long modelId) {
        List<Object> res = luaExecutor.evalMulti(
                LuaScriptExecutor.RECORD_UPSTREAM_429,
                List.of(RedisKeys.downscale(modelId)),
                String.valueOf(config.upstream429CooldownMs()),
                config.upstream429Factor().toPlainString(),
                config.upstream429MinFactor().toPlainString(),
                String.valueOf(config.upstream429RecoverAfterMs()),
                config.upstream429RecoverStep().toPlainString(),
                "0"
        );
        if (res != null && !res.isEmpty() && res.get(0) != null) {
            return new BigDecimal(String.valueOf(res.get(0)));
        }
        return BigDecimal.ONE;
    }

    @Override
    public QuotaResult quota(QuotaCommand cmd) {
        List<Object> res = luaExecutor.evalMulti(
                LuaScriptExecutor.QUOTA_CHECK_AND_INC,
                List.of(RedisKeys.userQuota(cmd.userId())),
                cmd.mode(),
                String.valueOf(cmd.quotaLimitMicro()),
                String.valueOf(cmd.periodMs()),
                String.valueOf(cmd.initWindowStartMs()),
                String.valueOf(cmd.initUsedMicro()),
                String.valueOf(cmd.deltaMicro())
        );
        boolean ok = toLong(res, 0, 0L) == 1L;
        long limitMicro = toLong(res, 1, -1L);
        long usedAfterMicro = toLong(res, 2, 0L);
        long remainingMicro = toLong(res, 3, -1L);
        long windowStartMs = toLong(res, 4, 0L);
        long resetMs = toLong(res, 5, -1L);
        return new QuotaResult(ok, limitMicro, usedAfterMicro, remainingMicro, windowStartMs, resetMs);
    }

    @Override
    public void registerFormalLease(LeaseHandle lease) {
        leaseHeartbeat.register(lease);
    }

    @Override
    public void unregisterFormalLease(String requestId) {
        leaseHeartbeat.unregister(requestId);
    }

    @Override
    public void sendQuotaSyncMessage(String messageGroup, String jsonBody) throws ClientException {
        mqSupport.sendQuotaFifo(config.quotaTopic(), config.quotaTag(), messageGroup, jsonBody);
    }

    @Override
    public BigDecimal readCurrentDownscaleFactor(long modelId) {
        RMap<String, String> map = redissonClient.getMap(RedisKeys.downscale(modelId), StringCodec.INSTANCE);
        Map<String, String> fields = map.getAll(Set.of("anchor_factor", "last_429_ms"));
        String anchorStr = fields.get("anchor_factor");
        String lastStr = fields.get("last_429_ms");
        BigDecimal anchor = anchorStr == null || anchorStr.isBlank() ? BigDecimal.ONE : new BigDecimal(anchorStr);
        long last429Ms = lastStr == null || lastStr.isBlank() ? 0L : Long.parseLong(lastStr);
        return CapacityMath.currentDownscaleFactor(
                anchor,
                last429Ms,
                System.currentTimeMillis(),
                config.upstream429RecoverAfterMs(),
                config.upstream429RecoverStep()
        );
    }

    @Override
    public long readGroupActiveConcurrency(long groupId, long modelId) {
        long nowMs = System.currentTimeMillis();
        var zset = redissonClient.getScoredSortedSet(RedisKeys.groupConc(groupId, modelId), StringCodec.INSTANCE);
        zset.removeRangeByScore(Double.NEGATIVE_INFINITY, true, nowMs, true);
        return zset.size();
    }

    @Override
    public long readUserActiveConcurrency(long userId, long groupId, long modelId) {
        long nowMs = System.currentTimeMillis();
        var zset = redissonClient.getScoredSortedSet(RedisKeys.userConc(userId, groupId, modelId), StringCodec.INSTANCE);
        zset.removeRangeByScore(Double.NEGATIVE_INFINITY, true, nowMs, true);
        return zset.size();
    }

    @Override
    public long readUserQueuedCount(long userId) {
        long nowMs = System.currentTimeMillis();
        var zset = redissonClient.getScoredSortedSet(RedisKeys.waitersUser(userId), StringCodec.INSTANCE);
        zset.removeRangeByScore(Double.NEGATIVE_INFINITY, true, nowMs, true);
        return zset.size();
    }

    @Override
    public String readStarvationHolder(long groupId, long modelId) {
        RMap<String, String> map = redissonClient.getMap(RedisKeys.reserve(groupId, modelId), StringCodec.INSTANCE);
        Map<String, String> fields = map.getAll(Set.of("holder_req_id", "expire_at_ms"));
        String holder = fields.get("holder_req_id");
        String expStr = fields.get("expire_at_ms");
        if (holder == null || holder.isBlank() || expStr == null) {
            return null;
        }
        long exp = Long.parseLong(expStr);
        return exp > System.currentTimeMillis() ? holder : null;
    }

    @Override
    public boolean pingRedis() {
        try {
            return redissonClient.getNodesGroup().pingAll();
        } catch (Exception ex) {
            return false;
        }
    }

    @Override
    public void reconcileActiveLiteTopics(List<String> localQueuedLiteTopics) {
        subscriptionManager.reconcile(localQueuedLiteTopics);
    }

    @Override
    public void closeWaitConsumer() {
        waitQueueConsumer.close();
        subscriptionManager.stop();
    }

    @Override
    public void stopHeartbeat() {
        leaseHeartbeat.stop();
    }

    @Override
    public void shutdown(Duration timeout) {
        closeWaitConsumer();
        stopHeartbeat();
        mqSupport.close();
    }

    private static long toLong(List<Object> list, int idx, long defaultVal) {
        if (list == null || idx >= list.size() || list.get(idx) == null) {
            return defaultVal;
        }
        Object v = list.get(idx);
        if (v instanceof Number n) {
            return n.longValue();
        }
        return Long.parseLong(String.valueOf(v));
    }
}
