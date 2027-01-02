package com.shoebill.supplier.internal.refresh;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/**
 * OAuth 凭证刷新观测指标（Micrometer / Prometheus）。
 */
@Component
public class CredentialRefreshMetrics {

    private final MeterRegistry meterRegistry;
    private final Counter dedupHitCounter;
    private final Counter compensateCounter;
    private final Timer waitTimer;
    private final AtomicInteger expiredUnrecoveredGauge = new AtomicInteger(0);
    private final ConcurrentHashMap<String, AtomicLong> accountLastUsedEpochSec = new ConcurrentHashMap<>();

    public CredentialRefreshMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        this.dedupHitCounter = Counter.builder("shoebill_credential_refresh_dedup_total")
                .description("Number of deduplicated automatic OAuth refresh tasks")
                .register(meterRegistry);
        this.compensateCounter = Counter.builder("shoebill_credential_refresh_compensate_total")
                .description("Number of compensation OAuth refresh tasks submitted")
                .register(meterRegistry);
        this.waitTimer = Timer.builder("shoebill_credential_refresh_wait_seconds")
                .description("Queue wait time between task creation and consumption")
                .register(meterRegistry);
        Gauge.builder("shoebill_credential_expired_unrecovered", expiredUnrecoveredGauge, AtomicInteger::get)
                .description("Current count of expired or REAUTH_REQUIRED OAuth credentials needing attention")
                .register(meterRegistry);
    }

    public void recordOutcome(String triggerType, String result) {
        String t = triggerType == null ? "UNKNOWN" : triggerType;
        String r = result == null ? "UNKNOWN" : result;
        Counter.builder("shoebill_credential_refresh_total")
                .tag("trigger", t)
                .tag("result", r)
                .register(meterRegistry)
                .increment();
    }

    public void recordDedupHit() {
        dedupHitCounter.increment();
    }

    public void recordCompensate() {
        compensateCounter.increment();
    }

    public void recordWaitMs(long waitMs) {
        if (waitMs >= 0L) {
            waitTimer.record(Duration.ofMillis(waitMs));
        }
    }

    public void setExpiredUnrecovered(int count) {
        expiredUnrecoveredGauge.set(Math.max(0, count));
    }

    public void recordAccountLastUsed(String accountCode, long epochSeconds) {
        if (accountCode == null || accountCode.isBlank()) {
            return;
        }
        accountLastUsedEpochSec.computeIfAbsent(accountCode, code -> {
            AtomicLong holder = new AtomicLong(epochSeconds);
            Gauge.builder("shoebill_account_last_used_epoch_seconds", holder, AtomicLong::get)
                    .tag("account", code)
                    .register(meterRegistry);
            return holder;
        }).set(epochSeconds);
    }
}
