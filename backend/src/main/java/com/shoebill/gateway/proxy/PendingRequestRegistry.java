package com.shoebill.gateway.proxy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class PendingRequestRegistry {

    private static final long TOMBSTONE_TTL_MS = 15 * 60 * 1000L;

    private final ConcurrentHashMap<String, PendingRequest> active = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> finishedTombstones = new ConcurrentHashMap<>();

    public void register(PendingRequest pr) {
        active.put(pr.requestId(), pr);
    }

    public PendingRequest get(String requestId) {
        return active.get(requestId);
    }

    public boolean isRecentlyFinished(String requestId) {
        Long exp = finishedTombstones.get(requestId);
        if (exp == null) {
            return false;
        }
        if (exp < System.currentTimeMillis()) {
            finishedTombstones.remove(requestId, exp);
            return false;
        }
        return true;
    }

    public void markFinished(PendingRequest pr) {
        if (pr == null) {
            return;
        }
        finishedTombstones.put(pr.requestId(), System.currentTimeMillis() + TOMBSTONE_TTL_MS);
        active.remove(pr.requestId(), pr);
    }

    public void remove(String requestId) {
        if (requestId != null) {
            active.remove(requestId);
        }
    }

    public List<PendingRequest> snapshotQueuedRequests() {
        List<PendingRequest> list = new ArrayList<>();
        for (PendingRequest pr : active.values()) {
            if (pr.currentState() == PendingRequest.LocalState.QUEUED) {
                list.add(pr);
            }
        }
        return list;
    }

    public Set<String> activeQueuedLiteTopics() {
        Set<String> topics = new HashSet<>();
        for (PendingRequest pr : active.values()) {
            if (pr.currentState() == PendingRequest.LocalState.QUEUED && pr.liteTopic() != null) {
                topics.add(pr.liteTopic());
            }
        }
        return topics;
    }

    public Map<String, Long> queuedCountByGroupModel() {
        Map<String, Long> counts = new HashMap<>();
        for (PendingRequest pr : active.values()) {
            if (pr.currentState() == PendingRequest.LocalState.QUEUED) {
                String k = pr.lease().groupId() + ":" + pr.lease().modelId();
                counts.merge(k, 1L, Long::sum);
            }
        }
        return counts;
    }

    public List<PendingRequest> snapshotAllActive() {
        return new ArrayList<>(active.values());
    }

    @Scheduled(fixedDelay = 60000L)
    public void purgeExpiredTombstones() {
        long now = System.currentTimeMillis();
        finishedTombstones.entrySet().removeIf(e -> e.getValue() < now);
    }
}
