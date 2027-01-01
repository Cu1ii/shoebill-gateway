package com.shoebill.common.pubsub;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.config.ShoebillProperties;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * 跨实例配置刷新 Redis Pub/Sub 广播器（供 settings、supplier、resourcegroup、identity 共享使用）。
 */
@Component
public class ConfigReloadBroadcaster implements SmartInitializingSingleton, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ConfigReloadBroadcaster.class);

    private final RedissonClient redissonClient;
    private final ShoebillProperties properties;
    private final ObjectMapper objectMapper;
    private final List<Consumer<String>> listeners = new CopyOnWriteArrayList<>();
    private final ExecutorService reloadExecutor = Executors.newSingleThreadExecutor(r ->
            Thread.ofPlatform().daemon(true).name("shoebill-config-reload").unstarted(r));
    private volatile int topicListenerId = -1;

    public ConfigReloadBroadcaster(
            RedissonClient redissonClient,
            ShoebillProperties properties,
            ObjectMapper objectMapper
    ) {
        this.redissonClient = redissonClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public void registerListener(Consumer<String> listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public void publish(String changedKeys, long targetId, String fingerprint) {
        try {
            String json = objectMapper.writeValueAsString(Map.of(
                    "event", "config_reload",
                    "changedKeys", changedKeys == null ? "" : changedKeys,
                    "targetId", targetId,
                    "sourceInstance", properties.instance().id(),
                    "fingerprint", fingerprint == null ? "" : fingerprint,
                    "occurredAtEpochMs", System.currentTimeMillis()
            ));
            redissonClient.getTopic(properties.pubsub().configReloadChannel(), StringCodec.INSTANCE)
                    .publish(json);
        } catch (Exception ex) {
            log.warn("Failed publishing config_reload RTopic message; 30s fallback will converge", ex);
        }
    }

    @Override
    public void afterSingletonsInstantiated() {
        try {
            RTopic topic = redissonClient.getTopic(properties.pubsub().configReloadChannel(), StringCodec.INSTANCE);
            this.topicListenerId = topic.addListener(String.class, (ch, msg) -> {
                for (Consumer<String> listener : listeners) {
                    reloadExecutor.execute(() -> {
                        try {
                            listener.accept(msg);
                        } catch (Exception ex) {
                            log.error("Async config_reload listener failed", ex);
                        }
                    });
                }
            });
        } catch (Exception ex) {
            log.warn("Failed subscribing config_reload RTopic, relying on 30s fallback", ex);
        }
    }

    @Override
    public void destroy() {
        if (topicListenerId != -1) {
            try {
                redissonClient.getTopic(properties.pubsub().configReloadChannel(), StringCodec.INSTANCE)
                        .removeListener(topicListenerId);
            } catch (Exception ignored) {
            }
        }
        reloadExecutor.shutdownNow();
    }
}
