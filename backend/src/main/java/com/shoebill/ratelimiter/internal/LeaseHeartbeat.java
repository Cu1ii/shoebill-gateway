package com.shoebill.ratelimiter.internal;

import com.shoebill.ratelimiter.dto.LeaseHandle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 正式租约心跳续租器。
 * 维护本实例活跃的正式租约集合，由单线程守护定时器按固定周期触发批量续租，调用
 * {@code renew_leases.lua} 原子刷新用户并发与分组并发 ZSet 中的过期时间戳分数，防止长请求租约被误淘汰。
 * 单批最多处理 500 对租约，并对 Redis Key 去重后传递 1-based 下标引用，降低网络与序列化开销。
 */
final class LeaseHeartbeat {

    private static final Logger log = LoggerFactory.getLogger(LeaseHeartbeat.class);
    private static final int MAX_BATCH_PAIRS = 500;

    private final ConcurrentHashMap<String, LeaseHandle> activeFormalLeases = new ConcurrentHashMap<>();
    private final LuaScriptExecutor luaExecutor;
    private final long leaseTtlMs;
    private final long heartbeatIntervalMs;
    private final ScheduledExecutorService scheduler;

    LeaseHeartbeat(LuaScriptExecutor luaExecutor, long leaseTtlMs, long heartbeatIntervalMs) {
        this.luaExecutor = luaExecutor;
        this.leaseTtlMs = leaseTtlMs;
        this.heartbeatIntervalMs = heartbeatIntervalMs;
        AtomicInteger seq = new AtomicInteger(1);
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = Thread.ofPlatform().daemon(true).name("shoebill-lease-hb-" + seq.getAndIncrement()).unstarted(r);
            return t;
        });
    }

    void start() {
        scheduler.scheduleAtFixedRate(
                this::renewAllOnce,
                heartbeatIntervalMs,
                heartbeatIntervalMs,
                TimeUnit.MILLISECONDS
        );
    }

    void register(LeaseHandle lease) {
        if (lease != null) {
            activeFormalLeases.put(lease.requestId(), lease);
        }
    }

    void unregister(String requestId) {
        if (requestId != null) {
            activeFormalLeases.remove(requestId);
        }
    }

    /**
     * 按 500 条为上限分批执行租约续期 Lua 脚本，返回成功续期的租约记录数。
     */
    int renewBatch(List<LeaseHandle> handles) {
        if (handles == null || handles.isEmpty()) {
            return 0;
        }
        int totalRenewed = 0;
        for (int start = 0; start < handles.size(); start += MAX_BATCH_PAIRS) {
            int end = Math.min(handles.size(), start + MAX_BATCH_PAIRS);
            List<LeaseHandle> sub = handles.subList(start, end);
            totalRenewed += executeSingleBatch(sub);
        }
        return totalRenewed;
    }

    private int executeSingleBatch(List<LeaseHandle> batch) {
        Map<String, Integer> keyIndex = new LinkedHashMap<>();
        List<Object> keys = new ArrayList<>();
        List<Object> args = new ArrayList<>(1 + batch.size() * 4);
        args.add(String.valueOf(leaseTtlMs));
        for (LeaseHandle handle : batch) {
            String uKey = RedisKeys.userConc(handle.userId(), handle.groupId(), handle.modelId());
            String gKey = RedisKeys.groupConc(handle.groupId(), handle.modelId());
            int uIdx = indexOfKey(keyIndex, keys, uKey);
            int gIdx = indexOfKey(keyIndex, keys, gKey);
            args.add(String.valueOf(uIdx));
            args.add(handle.requestId());
            args.add(String.valueOf(gIdx));
            args.add(handle.requestId());
        }
        long renewed = luaExecutor.evalInteger(LuaScriptExecutor.RENEW_LEASES, keys, args.toArray());
        return (int) renewed;
    }

    private static int indexOfKey(Map<String, Integer> keyIndex, List<Object> keys, String key) {
        Integer existing = keyIndex.get(key);
        if (existing != null) {
            return existing;
        }
        int idx = keys.size() + 1;
        keys.add(key);
        keyIndex.put(key, idx);
        return idx;
    }

    private void renewAllOnce() {
        try {
            if (activeFormalLeases.isEmpty()) {
                return;
            }
            List<LeaseHandle> snapshot = new ArrayList<>(activeFormalLeases.values());
            int renewed = renewBatch(snapshot);
            if (log.isDebugEnabled()) {
                log.debug("Renewed {} lease entries for {} active requests", renewed, snapshot.size());
            }
        } catch (Exception ex) {
            log.warn("Lease heartbeat renewal failed, will retry next interval: {}", ex.getMessage());
        }
    }

    void stop() {
        scheduler.shutdownNow();
    }
}
