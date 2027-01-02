package com.shoebill.reporter.internal;

import com.shoebill.reporter.dto.ActiveSlotSnapshot;
import com.shoebill.reporter.dto.CapacityGaugeRow;
import com.shoebill.reporter.dto.GroupLiveRow;
import com.shoebill.reporter.dto.LiveStatusView;
import com.shoebill.reporter.dto.RequestMetricEvent;
import com.shoebill.reporter.api.ShoebillReporter;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 基于 Micrometer 的指标采集与实时槽位实现，负责请求、排队、耗时、成本、Token 及并发容量指标上报。
 * 同时维护容量快照与内存中的活跃/排队槽位快照，为实时状态查询和看板聚合提供数据。
 */
public class ShoebillReporterImpl implements ShoebillReporter {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Duration[] EXEC_DURATION_BUCKETS = new Duration[]{
            Duration.ofMillis(100),
            Duration.ofMillis(500),
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofSeconds(5),
            Duration.ofSeconds(10),
            Duration.ofSeconds(20),
            Duration.ofSeconds(30),
            Duration.ofSeconds(60),
            Duration.ofSeconds(120),
            Duration.ofSeconds(300),
            Duration.ofSeconds(600)
    };
    private static final Duration[] QUEUE_WAIT_BUCKETS = new Duration[]{
            Duration.ofMillis(50),
            Duration.ofMillis(200),
            Duration.ofMillis(500),
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofSeconds(5),
            Duration.ofSeconds(10),
            Duration.ofSeconds(30),
            Duration.ofSeconds(60),
            Duration.ofSeconds(180),
            Duration.ofSeconds(600)
    };

    private final MeterRegistry meterRegistry;
    private final String instanceId;
    private final AtomicReference<List<CapacityGaugeRow>> capacitySnapshot = new AtomicReference<>(List.of());
    private final ConcurrentHashMap<String, Counter> counterCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Timer> timerCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicLong> gaugeHolders = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ActiveSlotSnapshot> activeSlots = new ConcurrentHashMap<>();

    public ShoebillReporterImpl(MeterRegistry meterRegistry, String instanceId) {
        this.meterRegistry = meterRegistry;
        this.instanceId = safe(instanceId, "unknown");
    }

    /**
     * 记录单次请求的计数、排队/执行耗时、成本及分类型 Token 指标，并缓存已注册的 Meter。
     */
    @Override
    public void recordRequest(RequestMetricEvent event) {
        String model = safe(event.modelCode(), "unknown");
        String group = safe(event.groupName(), "unknown");
        String provider = safe(event.providerName(), "unknown");
        String providerKey = safe(event.providerKeyName(), "none");
        String disposition = safe(event.disposition(), "unknown");
        String rejectReason = safe(event.rejectReason(), "none");
        String triggerCondition = safe(event.triggerCondition(), "none");
        String outcomeClass = safe(event.outcomeClass(), "failed");

        String reqKey = "req:" + model + '|' + group + '|' + provider + '|' + disposition
                + '|' + rejectReason + '|' + triggerCondition + '|' + outcomeClass;
        Counter counter = counterCache.computeIfAbsent(reqKey, k -> Counter.builder("shoebill.requests")
                .tag("model", model)
                .tag("group", group)
                .tag("provider", provider)
                .tag("disposition", disposition)
                .tag("reject_reason", rejectReason)
                .tag("trigger_condition", triggerCondition)
                .tag("outcome_class", outcomeClass)
                .register(meterRegistry));
        counter.increment();

        if (event.queueWaitMs() > 0L) {
            String qwKey = "qw:" + model + '|' + group;
            Timer timer = timerCache.computeIfAbsent(qwKey, k -> Timer.builder("shoebill.queue.wait")
                    .tag("model", model)
                    .tag("group", group)
                    .serviceLevelObjectives(QUEUE_WAIT_BUCKETS)
                    .register(meterRegistry));
            timer.record(event.queueWaitMs(), TimeUnit.MILLISECONDS);
        }

        if (event.execDurationMs() > 0L && isExecMeasuredDisposition(disposition)) {
            String edKey = "ed:" + model + '|' + group;
            Timer timer = timerCache.computeIfAbsent(edKey, k -> Timer.builder("shoebill.exec.duration")
                    .tag("model", model)
                    .tag("group", group)
                    .serviceLevelObjectives(EXEC_DURATION_BUCKETS)
                    .register(meterRegistry));
            timer.record(event.execDurationMs(), TimeUnit.MILLISECONDS);
        }

        if (event.costUsd().compareTo(java.math.BigDecimal.ZERO) > 0) {
            String costKey = "cost:" + model + '|' + group + '|' + provider;
            Counter costCounter = counterCache.computeIfAbsent(costKey, k -> Counter.builder("shoebill.cost.usd")
                    .tag("model", model)
                    .tag("group", group)
                    .tag("provider", provider)
                    .register(meterRegistry));
            costCounter.increment(event.costUsd().doubleValue());

            String acctCostKey = "acct_cost:" + provider + '|' + providerKey + '|' + model;
            Counter acctCostCounter = counterCache.computeIfAbsent(acctCostKey, k -> Counter.builder("shoebill.account.cost.usd")
                    .tag("provider", provider)
                    .tag("provider_key", providerKey)
                    .tag("model", model)
                    .register(meterRegistry));
            acctCostCounter.increment(event.costUsd().doubleValue());
        }

        long uncachedInput = Math.max(0L, event.inputTokens() - event.cachedInputTokens());
        recordTokenMetric(provider, providerKey, model, "uncached_input", uncachedInput);
        recordTokenMetric(provider, providerKey, model, "cached_input", event.cachedInputTokens());
        recordTokenMetric(provider, providerKey, model, "output", event.outputTokens());

        if (!"none".equals(providerKey)) {
            String acctReqKey = "acct_req:" + provider + '|' + providerKey + '|' + model;
            Counter acctReqCounter = counterCache.computeIfAbsent(acctReqKey, k -> Counter.builder("shoebill.account.requests")
                    .tag("provider", provider)
                    .tag("provider_key", providerKey)
                    .tag("model", model)
                    .register(meterRegistry));
            acctReqCounter.increment();
        }
    }

    private void recordTokenMetric(
            String provider,
            String providerKey,
            String model,
            String tokenType,
            long amount
    ) {
        if (amount <= 0L) {
            return;
        }
        String key = "tok:" + provider + '|' + providerKey + '|' + model + '|' + tokenType;
        Counter counter = counterCache.computeIfAbsent(key, k -> Counter.builder("shoebill.tokens")
                .tag("provider", provider)
                .tag("provider_key", providerKey)
                .tag("model", model)
                .tag("token_type", tokenType)
                .register(meterRegistry));
        counter.increment(amount);
    }

    @Override
    public void recordServiceQpsRejected() {
        Counter qpsCounter = counterCache.computeIfAbsent("qps:" + instanceId, k ->
                Counter.builder("shoebill.service.qps.rejected")
                        .tag("instance", instanceId)
                        .register(meterRegistry));
        qpsCounter.increment();

        recordRequest(new RequestMetricEvent(
                "unknown",
                "unknown",
                "unknown",
                "rejected",
                "service_rate_limit",
                "none",
                "failed",
                0L,
                0L,
                false
        ));
    }

    @Override
    public void recordQueueEnqueued(String modelCode, String groupName, String triggerCondition) {
        String model = safe(modelCode, "unknown");
        String group = safe(groupName, "unknown");
        String trigger = safe(triggerCondition, "none");
        String key = "qe:" + model + '|' + group + '|' + trigger;
        Counter counter = counterCache.computeIfAbsent(key, k -> Counter.builder("shoebill.queue.enqueued")
                .tag("model", model)
                .tag("group", group)
                .tag("trigger_condition", trigger)
                .register(meterRegistry));
        counter.increment();
    }

    @Override
    public void recordUpstream429(String modelCode, String providerName) {
        String model = safe(modelCode, "unknown");
        String provider = safe(providerName, "unknown");
        String key = "u429:" + model + '|' + provider;
        Counter counter = counterCache.computeIfAbsent(key, k -> Counter.builder("shoebill.upstream.429")
                .tag("model", model)
                .tag("provider", provider)
                .register(meterRegistry));
        counter.increment();
    }

    /**
     * 更新容量快照并同步模型、分组及实例维度的并发与排队 Gauge。
     */
    @Override
    public void refreshCapacityGauges(List<CapacityGaugeRow> rows) {
        List<CapacityGaugeRow> safeRows = rows == null ? List.of() : List.copyOf(rows);
        capacitySnapshot.set(safeRows);
        for (CapacityGaugeRow row : safeRows) {
            String model = safe(row.modelCode(), "unknown");
            putModelGauge("shoebill.model.configured.concurrency", model, row.modelConfiguredConc());
            putModelGauge("shoebill.model.available.concurrency", model, row.modelAvailableConc());
            putModelGauge("shoebill.model.active.concurrency", model, row.modelActiveConc());

            if (row.groupName() != null && !row.groupName().isBlank()) {
                String group = row.groupName();
                String inst = safe(row.instanceId(), instanceId);
                putGroupGauge("shoebill.group.configured.concurrency", model, group, row.groupConfiguredConc());
                putGroupGauge("shoebill.group.available.concurrency", model, group, row.groupAvailableConc());
                putGroupGauge("shoebill.group.active.concurrency", model, group, row.groupActiveConc());
                putInstanceGauge("shoebill.instance.queued.requests", model, group, inst, row.instanceQueuedRequests());
            }
        }
    }

    @Override
    public LiveStatusView getLiveStatus() {
        List<GroupLiveRow> groups = capacitySnapshot.get().stream()
                .map(r -> new GroupLiveRow(
                        r.modelCode(),
                        r.groupName(),
                        r.groupConfiguredConc(),
                        r.groupAvailableConc(),
                        r.groupActiveConc(),
                        r.instanceQueuedRequests()))
                .toList();
        return new LiveStatusView(LocalDateTime.now().format(TS_FMT), groups, List.of());
    }

    /**
     * 登记或更新活跃请求槽位快照（含排队中的请求）。
     */
    @Override
    public void registerActiveSlot(ActiveSlotSnapshot slot) {
        if (slot != null && slot.requestId() != null) {
            activeSlots.put(slot.requestId(), slot);
        }
    }

    @Override
    public void unregisterActiveSlot(String requestId) {
        if (requestId != null) {
            activeSlots.remove(requestId);
        }
    }

    @Override
    public List<ActiveSlotSnapshot> listActiveSlots() {
        return List.copyOf(activeSlots.values());
    }

    @Override
    public Map<String, Long> queuedCountByGroupModel() {
        Map<String, Long> counts = new HashMap<>();
        for (ActiveSlotSnapshot slot : activeSlots.values()) {
            if (slot.queued()) {
                counts.merge(slot.groupId() + ":" + slot.modelId(), 1L, Long::sum);
            }
        }
        return counts;
    }

    private void putModelGauge(String name, String model, long value) {
        String key = name + '|' + model;
        AtomicLong holder = gaugeHolders.computeIfAbsent(key, k -> {
            AtomicLong atomic = new AtomicLong(value);
            Gauge.builder(name, atomic, AtomicLong::doubleValue)
                    .tag("model", model)
                    .register(meterRegistry);
            return atomic;
        });
        holder.set(value);
    }

    private void putGroupGauge(String name, String model, String group, long value) {
        String key = name + '|' + model + '|' + group;
        AtomicLong holder = gaugeHolders.computeIfAbsent(key, k -> {
            AtomicLong atomic = new AtomicLong(value);
            Gauge.builder(name, atomic, AtomicLong::doubleValue)
                    .tag("model", model)
                    .tag("group", group)
                    .register(meterRegistry);
            return atomic;
        });
        holder.set(value);
    }

    private void putInstanceGauge(String name, String model, String group, String inst, long value) {
        String key = name + '|' + model + '|' + group + '|' + inst;
        AtomicLong holder = gaugeHolders.computeIfAbsent(key, k -> {
            AtomicLong atomic = new AtomicLong(value);
            Gauge.builder(name, atomic, AtomicLong::doubleValue)
                    .tag("model", model)
                    .tag("group", group)
                    .tag("instance", inst)
                    .register(meterRegistry);
            return atomic;
        });
        holder.set(value);
    }

    private static boolean isExecMeasuredDisposition(String disposition) {
        return "direct_allow".equals(disposition)
                || "queued_allow".equals(disposition)
                || "exec_timeout".equals(disposition);
    }

    private static String safe(String val, String fallback) {
        return (val == null || val.isBlank()) ? fallback : val;
    }
}
