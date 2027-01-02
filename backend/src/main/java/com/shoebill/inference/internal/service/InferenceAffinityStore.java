package com.shoebill.inference.internal.service;

import com.shoebill.settings.api.SettingsApi;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 会话负载亲和记忆表：优先按请求头 X-Session-Id，兜底 userCode + ":" + requestedModel，默认 TTL 300s。
 */
@Component
public class InferenceAffinityStore {

    private final SettingsApi settingsApi;
    private final ConcurrentHashMap<String, AffinityTarget> entries = new ConcurrentHashMap<>();

    public InferenceAffinityStore(SettingsApi settingsApi) {
        this.settingsApi = settingsApi;
    }

    public static String resolveAffinityKey(String sessionHeader, String userCode, String requestedModel) {
        if (sessionHeader != null && !sessionHeader.isBlank()) {
            return "sid:" + sessionHeader.trim();
        }
        return "um:" + (userCode == null ? "" : userCode) + ":" + (requestedModel == null ? "" : requestedModel);
    }

    public Optional<AffinityTarget> get(String affinityKey) {
        if (affinityKey == null || affinityKey.isBlank()) {
            return Optional.empty();
        }
        AffinityTarget target = entries.get(affinityKey);
        if (target == null) {
            return Optional.empty();
        }
        if (System.currentTimeMillis() > target.expiresAtMs()) {
            entries.remove(affinityKey, target);
            return Optional.empty();
        }
        return Optional.of(target);
    }

    public void recordSuccess(String affinityKey, long modelId, String accountCode) {
        if (affinityKey == null || affinityKey.isBlank() || accountCode == null || accountCode.isBlank()) {
            return;
        }
        long ttlSec = Math.max(1L, settingsApi.current().affinityTtlSeconds());
        entries.put(affinityKey, new AffinityTarget(modelId, accountCode, System.currentTimeMillis() + ttlSec * 1000L));
    }

    public void invalidateAccount(String affinityKey, String accountCode) {
        if (affinityKey == null || accountCode == null) {
            return;
        }
        entries.computeIfPresent(affinityKey, (k, existing) ->
                existing.accountCode().equals(accountCode) ? null : existing);
    }

    @Scheduled(fixedDelay = 60_000L)
    public void evictExpired() {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, AffinityTarget> entry : entries.entrySet()) {
            if (now > entry.getValue().expiresAtMs()) {
                entries.remove(entry.getKey(), entry.getValue());
            }
        }
    }

    public record AffinityTarget(long modelId, String accountCode, long expiresAtMs) {}
}
