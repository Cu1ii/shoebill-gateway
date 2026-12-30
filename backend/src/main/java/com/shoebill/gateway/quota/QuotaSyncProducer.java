package com.shoebill.gateway.quota;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.gateway.proxy.TokenSettlementMath;
import com.shoebill.ratelimiter.QuotaCommand;
import com.shoebill.ratelimiter.QuotaResult;
import com.shoebill.ratelimiter.RateLimiterFacade;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class QuotaSyncProducer implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(QuotaSyncProducer.class);
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int RETRY_CAPACITY = 10_000;

    private final RateLimiterFacade rateLimiterFacade;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<Long, CompletableFuture<Void>> userSendChains = new ConcurrentHashMap<>();
    private final ArrayBlockingQueue<QuotaSyncEvent> retryQueue = new ArrayBlockingQueue<>(RETRY_CAPACITY);
    private final Set<Long> recentActiveUsers = ConcurrentHashMap.newKeySet();
    private final ExecutorService sendExecutor = Executors.newFixedThreadPool(4, r ->
            Thread.ofPlatform().daemon(true).name("shoebill-quota-mq-pub").unstarted(r));

    public QuotaSyncProducer(RateLimiterFacade rateLimiterFacade, ObjectMapper objectMapper) {
        this.rateLimiterFacade = rateLimiterFacade;
        this.objectMapper = objectMapper;
    }

    public void enqueueUserQuotaSync(long userId, long windowStartMs, BigDecimal quotaUsedUsd) {
        recentActiveUsers.add(userId);
        String windowStartTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(windowStartMs), SHANGHAI).format(TS_FMT);
        BigDecimal normalized = (quotaUsedUsd == null || quotaUsedUsd.compareTo(BigDecimal.ZERO) < 0)
                ? TokenSettlementMath.ZERO_USD
                : quotaUsedUsd.setScale(6, RoundingMode.HALF_UP);
        QuotaSyncEvent evt = new QuotaSyncEvent(userId, windowStartTime, normalized, System.currentTimeMillis());
        submitPerUserOrdered(evt);
    }

    private void submitPerUserOrdered(QuotaSyncEvent evt) {
        userSendChains.compute(evt.userId(), (uid, prev) -> {
            CompletableFuture<Void> base = (prev == null || prev.isDone())
                    ? CompletableFuture.completedFuture(null)
                    : prev;
            return base.thenRunAsync(() -> sendNowOrOfferRetry(evt), sendExecutor);
        });
    }

    private void sendNowOrOfferRetry(QuotaSyncEvent evt) {
        try {
            String json = objectMapper.writeValueAsString(Map.of(
                    "userId", evt.userId(),
                    "windowStartTime", evt.windowStartTime(),
                    "quotaUsed", evt.quotaUsedUsd().setScale(6, RoundingMode.HALF_UP).toPlainString(),
                    "eventTimeMs", evt.eventTimeMs()
            ));
            rateLimiterFacade.sendQuotaSyncMessage(String.valueOf(evt.userId()), json);
        } catch (Exception ex) {
            log.warn("Failed sending quota sync FIFO message for userId={}, queuing retry", evt.userId(), ex);
            if (!retryQueue.offer(evt)) {
                log.error("Quota sync retry queue full; dropping event for userId={} (30s snapshot fallback will reconcile)",
                        evt.userId());
            }
        }
    }

    @Scheduled(fixedDelay = 30000L)
    public void flushRetriesAndReconcileActiveUsers() {
        int maxDrain = Math.min(200, retryQueue.size());
        for (int i = 0; i < maxDrain; i++) {
            QuotaSyncEvent evt = retryQueue.poll();
            if (evt == null) {
                break;
            }
            submitPerUserOrdered(evt);
        }

        if (recentActiveUsers.isEmpty()) {
            return;
        }
        ListSnapshot:
        for (Long userId : Set.copyOf(recentActiveUsers)) {
            recentActiveUsers.remove(userId);
            try {
                QuotaResult snap = rateLimiterFacade.quota(new QuotaCommand(
                        "check", userId, -1L, 0L, System.currentTimeMillis(), 0L, 0L
                ));
                if (snap.windowStartMs() > 0L) {
                    String windowStartTime = LocalDateTime
                            .ofInstant(Instant.ofEpochMilli(snap.windowStartMs()), SHANGHAI)
                            .format(TS_FMT);
                    submitPerUserOrdered(new QuotaSyncEvent(
                            userId, windowStartTime, TokenSettlementMath.microToUsd(snap.usedAfterMicro()), System.currentTimeMillis()
                    ));
                }
            } catch (Exception ex) {
                log.warn("30s quota snapshot reconcile failed for userId={}", userId, ex);
            }
        }
    }

    @Override
    public void destroy() {
        sendExecutor.shutdownNow();
    }

    private record QuotaSyncEvent(long userId, String windowStartTime, BigDecimal quotaUsedUsd, long eventTimeMs) {}
}
