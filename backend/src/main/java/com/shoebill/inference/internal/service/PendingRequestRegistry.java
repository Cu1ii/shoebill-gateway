package com.shoebill.inference.internal.service;

import com.shoebill.inference.internal.service.PendingRequest.LocalState;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class PendingRequestRegistry {

    private static final long FINISHED_TOMBSTONE_TTL_MS = 60_000L;

    private final ConcurrentHashMap<String, PendingRequest> active = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, PendingRequest> byLeaseRequestId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> recentlyFinished = new ConcurrentHashMap<>();

    public void register(PendingRequest pr) {
        active.put(pr.requestId(), pr);
        byLeaseRequestId.put(pr.activeLeaseRequestId(), pr);
    }

    public void rebindLeaseRequestId(PendingRequest pr, String oldLeaseId, String newLeaseId) {
        if (oldLeaseId != null && !oldLeaseId.equals(pr.requestId())) {
            byLeaseRequestId.remove(oldLeaseId, pr);
        }
        pr.setActiveLeaseRequestId(newLeaseId);
        byLeaseRequestId.put(newLeaseId, pr);
    }

    public PendingRequest get(String idOrLeaseId) {
        PendingRequest direct = active.get(idOrLeaseId);
        return direct != null ? direct : byLeaseRequestId.get(idOrLeaseId);
    }

    public void markFinished(PendingRequest pr) {
        if (pr == null) return;
        pr.markFinished();
        pr.cancelQueueTimers();
        active.remove(pr.requestId());
        byLeaseRequestId.remove(pr.activeLeaseRequestId());
        recentlyFinished.put(pr.requestId(), System.currentTimeMillis() + FINISHED_TOMBSTONE_TTL_MS);
        if (!pr.activeLeaseRequestId().equals(pr.requestId())) {
            recentlyFinished.put(pr.activeLeaseRequestId(), System.currentTimeMillis() + FINISHED_TOMBSTONE_TTL_MS);
        }
    }

    public boolean isRecentlyFinished(String id) {
        Long exp = recentlyFinished.get(id);
        if (exp == null) return false;
        if (System.currentTimeMillis() > exp) {
            recentlyFinished.remove(id, exp);
            return false;
        }
        return true;
    }

    public Set<String> activeQueuedLiteTopics() {
        Set<String> topics = new LinkedHashSet<>();
        for (PendingRequest pr : active.values()) {
            if (pr.currentState() == LocalState.QUEUED && pr.liteTopic() != null) {
                topics.add(pr.liteTopic());
            }
        }
        return topics;
    }

    public Map<String, Long> queuedCountByGroupModel() {
        Map<String, Long> counts = new HashMap<>();
        for (PendingRequest pr : active.values()) {
            if (pr.currentState() == LocalState.QUEUED) {
                String key = pr.lease().groupId() + ":" + pr.lease().modelId();
                counts.merge(key, 1L, Long::sum);
            }
        }
        return counts;
    }

    public List<PendingRequest> snapshotAllActive() {
        return new ArrayList<>(active.values());
    }

    @Scheduled(fixedDelay = 30_000L)
    public void cleanupExpiredTombstones() {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Long> e : recentlyFinished.entrySet()) {
            if (now > e.getValue()) {
                recentlyFinished.remove(e.getKey(), e.getValue());
            }
        }
    }
}
