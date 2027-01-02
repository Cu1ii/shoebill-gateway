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

/**
 * 本实例在途请求注册表，维护请求 ID / 租约请求 ID 到 {@link PendingRequest} 的并发索引。
 * <p>核心不变量：</p>
 * <ul>
 *   <li>请求结束时原子地置为 FINISHED、取消排队定时器、从活动索引移除，并写入 60 秒墓碑记录，供迟到的放行通知识别已终结请求。</li>
 *   <li>故障转移更换租约请求 ID 时通过 {@link #rebindLeaseRequestId} 同步重绑定索引，保持原始 requestId 映射不丢失。</li>
 *   <li>提供当前 QUEUED 请求的轻量主题集合与按“用户组:模型”维度的排队计数快照；墓碑由定时任务每 30 秒清理过期项。</li>
 * </ul>
 */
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

    /** 将请求标记完成、清理定时器与活动索引，并写入带过期时间的墓碑记录以防迟到回调重复处理。 */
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
