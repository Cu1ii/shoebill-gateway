package com.shoebill.ratelimiter.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.apache.rocketmq.client.apis.ClientException;
import org.apache.rocketmq.client.apis.consumer.LitePushConsumer;
import org.apache.rocketmq.client.java.exception.LiteSubscriptionQuotaExceededException;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * LiteTopic 订阅管理器。
 * 负责 RocketMQ LitePushConsumer 的选择性订阅（liteSelective）生命周期管理：按需订阅、空闲超时退订、
 * 触发 Lite 订阅配额上限时按最久未活跃顺序淘汰空闲订阅并重试。
 * 同时借助 Redisson RTopic（liteActiveChannel）广播/接收 {@code lite_active} 消息实现跨实例协同订阅，
 * 并提供定期 reconcile 对账兜底，兼顾降低无效消费与避免漏订阅。
 */
final class LiteSubscriptionManager {

    private static final Logger log = LoggerFactory.getLogger(LiteSubscriptionManager.class);

    private final boolean liteSelective;
    private final long idleUnsubscribeMs;
    private final RedissonClient redissonClient;
    private final String liteActiveChannel;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, ChannelSubState> channels = new ConcurrentHashMap<>();
    private final ScheduledExecutorService maintenanceExecutor;

    private volatile LitePushConsumer consumer;
    private volatile Supplier<Set<String>> localActiveTopicSupplier = Set::of;
    private volatile int topicListenerId = -1;

    LiteSubscriptionManager(
            boolean liteSelective,
            long idleUnsubscribeSeconds,
            RedissonClient redissonClient,
            String liteActiveChannel,
            ObjectMapper objectMapper
    ) {
        this.liteSelective = liteSelective;
        this.idleUnsubscribeMs = Math.max(10L, idleUnsubscribeSeconds) * 1000L;
        this.redissonClient = redissonClient;
        this.liteActiveChannel = liteActiveChannel;
        this.objectMapper = objectMapper;
        this.maintenanceExecutor = Executors.newSingleThreadScheduledExecutor(r ->
                Thread.ofPlatform().daemon(true).name("shoebill-lite-sub-mgr").unstarted(r));
    }

    void start(LitePushConsumer consumer, Supplier<Set<String>> localActiveTopicSupplier) {
        this.consumer = consumer;
        if (localActiveTopicSupplier != null) {
            this.localActiveTopicSupplier = localActiveTopicSupplier;
        }
        try {
            RTopic topic = redissonClient.getTopic(liteActiveChannel, StringCodec.INSTANCE);
            this.topicListenerId = topic.addListener(String.class, (channel, msg) -> onBroadcastMessage(msg));
        } catch (Exception ex) {
            log.warn("Failed subscribing Redisson RTopic {} on startup (30s reconcile will compensate)",
                    liteActiveChannel, ex);
        }
        if (liteSelective) {
            maintenanceExecutor.scheduleWithFixedDelay(this::evictIdleChannels, 10L, 10L, TimeUnit.SECONDS);
        }
    }

    /**
     * 确保当前实例已订阅指定 LiteTopic；配额超限时尝试淘汰一个最久空闲的非本地活跃订阅后重试一次。
     */
    void ensureSubscribed(String liteTopic) throws ClientException {
        if (liteTopic == null || liteTopic.isBlank()) {
            return;
        }
        ChannelSubState state = channels.computeIfAbsent(liteTopic, k -> new ChannelSubState());
        state.touch();
        if (!liteSelective || consumer == null) {
            state.subscribed = true;
            return;
        }
        if (state.subscribed) {
            return;
        }
        state.lock.lock();
        try {
            if (state.subscribed) {
                return;
            }
            try {
                consumer.subscribeLite(liteTopic);
                state.subscribed = true;
                state.touch();
            } catch (LiteSubscriptionQuotaExceededException quotaEx) {
                log.warn("Lite subscription quota exceeded for {}; attempting 1 idle eviction", liteTopic);
                if (evictOldestIdleChannel()) {
                    consumer.subscribeLite(liteTopic);
                    state.subscribed = true;
                    state.touch();
                } else {
                    throw quotaEx;
                }
            }
        } finally {
            state.lock.unlock();
        }
    }

    void markActivity(String liteTopic) {
        if (liteTopic != null && !liteTopic.isBlank()) {
            channels.computeIfAbsent(liteTopic, k -> new ChannelSubState()).touch();
        }
    }

    void broadcastLiteActiveAsync(String liteTopic, long groupId, long modelId, long userId, long expireAtMs) {
        try {
            String json = objectMapper.writeValueAsString(Map.of(
                    "type", "lite_active",
                    "liteTopic", liteTopic,
                    "groupId", groupId,
                    "modelId", modelId,
                    "userId", userId,
                    "expireAtMs", expireAtMs
            ));
            redissonClient.getTopic(liteActiveChannel, StringCodec.INSTANCE).publishAsync(json);
        } catch (Exception ex) {
            log.warn("Failed broadcasting lite_active for {}", liteTopic, ex);
        }
    }

    /**
     * 结合本地排队 LiteTopic 与活跃主题集合进行订阅对账，并广播兜底活跃消息防止跨实例订阅遗漏。
     */
    void reconcile(List<String> localQueuedLiteTopics) {
        Set<String> active = new HashSet<>();
        if (localQueuedLiteTopics != null) {
            active.addAll(localQueuedLiteTopics);
        }
        active.addAll(localActiveTopicSupplier.get());
        long now = System.currentTimeMillis();
        for (String lt : active) {
            try {
                ensureSubscribed(lt);
                broadcastLiteActiveFallback(lt, now + idleUnsubscribeMs);
            } catch (Exception ex) {
                log.warn("Reconcile subscribeLite failed for {}", lt, ex);
            }
        }
    }

    private void broadcastLiteActiveFallback(String liteTopic, long expireAtMs) {
        try {
            String json = objectMapper.writeValueAsString(Map.of(
                    "type", "lite_active",
                    "liteTopic", liteTopic,
                    "expireAtMs", expireAtMs
            ));
            redissonClient.getTopic(liteActiveChannel, StringCodec.INSTANCE).publishAsync(json);
        } catch (Exception ex) {
            log.debug("Fallback lite_active broadcast skipped for {}", liteTopic, ex);
        }
    }

    private void onBroadcastMessage(String msg) {
        try {
            JsonNode root = objectMapper.readTree(msg);
            String liteTopic = root.path("liteTopic").asText("");
            if (liteTopic.isBlank()) {
                return;
            }
            ensureSubscribed(liteTopic);
        } catch (Exception ex) {
            log.warn("Failed handling lite_active broadcast: {}", ex.getMessage());
        }
    }

    private boolean evictOldestIdleChannel() {
        Set<String> localActive = localActiveTopicSupplier.get();
        List<Map.Entry<String, ChannelSubState>> candidates = channels.entrySet().stream()
                .filter(e -> e.getValue().subscribed && !localActive.contains(e.getKey()))
                .sorted(Comparator.comparingLong(e -> e.getValue().lastActiveAtMs.get()))
                .toList();
        for (Map.Entry<String, ChannelSubState> entry : candidates) {
            if (tryUnsubscribe(entry.getKey(), entry.getValue(), localActive)) {
                return true;
            }
        }
        return false;
    }

    private void evictIdleChannels() {
        if (consumer == null || !liteSelective) {
            return;
        }
        long now = System.currentTimeMillis();
        Set<String> localActive = localActiveTopicSupplier.get();
        for (Map.Entry<String, ChannelSubState> entry : channels.entrySet()) {
            ChannelSubState state = entry.getValue();
            if (!state.subscribed || localActive.contains(entry.getKey())) {
                continue;
            }
            if ((now - state.lastActiveAtMs.get()) > idleUnsubscribeMs) {
                tryUnsubscribe(entry.getKey(), state, localActive);
            }
        }
    }

    private boolean tryUnsubscribe(String liteTopic, ChannelSubState state, Set<String> localActive) {
        if (!state.lock.tryLock()) {
            return false;
        }
        try {
            if (!state.subscribed || localActive.contains(liteTopic)) {
                return false;
            }
            consumer.unsubscribeLite(liteTopic);
            state.subscribed = false;
            channels.remove(liteTopic, state);
            return true;
        } catch (Exception ex) {
            log.warn("Failed unsubscribing idle liteTopic {}", liteTopic, ex);
            return false;
        } finally {
            state.lock.unlock();
        }
    }

    void stop() {
        maintenanceExecutor.shutdownNow();
        if (topicListenerId != -1) {
            try {
                redissonClient.getTopic(liteActiveChannel, StringCodec.INSTANCE).removeListener(topicListenerId);
            } catch (Exception ignored) {
            }
        }
    }

    private static final class ChannelSubState {
        final ReentrantLock lock = new ReentrantLock();
        final AtomicLong lastActiveAtMs = new AtomicLong(System.currentTimeMillis());
        volatile boolean subscribed = false;

        void touch() {
            lastActiveAtMs.set(System.currentTimeMillis());
        }
    }
}
