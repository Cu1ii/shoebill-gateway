package com.shoebill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.gateway.config.ShoebillProperties;
import com.shoebill.gateway.proxy.SseLineSubscriber;
import com.shoebill.gateway.proxy.TokenEstimator;
import com.shoebill.gateway.proxy.TokenSettlementMath;
import com.shoebill.gateway.proxy.TokenSettlementMath.ParsedUsage;
import com.shoebill.ratelimiter.CapacityMath;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CoreRateLimitMathAndTokenTest {

    @Test
    void capacityMathUsesStrictBigDecimalStepOrder() {
        // Order-sensitive example from TechDesign Ch 2: total=25, pct=50%, factor=0.5
        // Step 1: floor(25 * 0.5) = 12; Step 2: ceil(12 * 50 / 100) = 6 (NOT 7)
        assertEquals(12L, CapacityMath.effectiveModelConcurrency(25L, new BigDecimal("0.5")));
        assertEquals(6L, CapacityMath.effectiveGroupConcurrency(25L, new BigDecimal("0.5"), new BigDecimal("50")));

        // 20 total, 70% / 30%, factor 0.80 -> effModel=16, A=12, B=5
        assertEquals(16L, CapacityMath.effectiveModelConcurrency(20L, new BigDecimal("0.80")));
        assertEquals(12L, CapacityMath.effectiveGroupConcurrency(20L, new BigDecimal("0.80"), new BigDecimal("70")));
        assertEquals(5L, CapacityMath.effectiveGroupConcurrency(20L, new BigDecimal("0.80"), new BigDecimal("30")));

        // Group rate floor + unlimited null
        assertEquals(84L, CapacityMath.groupRate(120L, new BigDecimal("70")));
        assertEquals(0L, CapacityMath.groupRate(null, new BigDecimal("70")));

        // 429 recovery after 60s quiet
        BigDecimal recovered = CapacityMath.currentDownscaleFactor(
                new BigDecimal("0.640000"),
                1_000L,
                121_000L,
                60_000L,
                new BigDecimal("0.10")
        );
        assertEquals(0, recovered.compareTo(new BigDecimal("0.740000")));
    }

    @Test
    void tokenEstimatorUsesExactJtokkitAndBigDecimalOver100k() throws Exception {
        TokenEstimator estimator = new TokenEstimator(testProperties());

        long shortTokens = estimator.estimateTextTokens("Hello Shoebill Gateway!");
        assertTrue(shortTokens > 0L && shortTokens < 15L);

        // Over 100k threshold -> pure BigDecimal CEILING(utf8Bytes / 3.2)
        String longText = "a".repeat(100_001);
        long expectedLong = 31_251L; // ceil(100001 / 3.2)
        assertEquals(expectedLong, estimator.estimateTextTokens(longText));

        // Multi-message total > 100k triggers whole-message BigDecimal ceiling + structural overhead
        JsonNode messages = new ObjectMapper().readTree(
                "[{\"role\":\"user\",\"content\":\"" + "b".repeat(60_000) + "\"},"
                        + "{\"role\":\"user\",\"content\":\"" + "c".repeat(45_000) + "\"}]"
        );
        long expectedMulti = 32_813L + (2L * 4L + 3L); // ceil(105000 / 3.2) = 32812.5 -> 32813
        assertEquals(expectedMulti, estimator.estimateInputTokens(messages));
    }

    @Test
    void sseLineSubscriberHandlesPreHeaderGateMultilineAndFlush() {
        List<String> events = new ArrayList<>();
        AtomicInteger errorStatus = new AtomicInteger(0);
        AtomicInteger completes = new AtomicInteger(0);

        SseLineSubscriber okSub = new SseLineSubscriber(new SseLineSubscriber.StreamEventSink() {
            @Override
            public void onUpstreamHttpError(int statusCode) {
                errorStatus.set(statusCode);
            }

            @Override
            public void onUpstreamSseData(String payload) {
                events.add(payload);
            }

            @Override
            public void onUpstreamStreamError(Throwable error) {
            }

            @Override
            public void onUpstreamStreamComplete() {
                completes.incrementAndGet();
            }
        });

        okSub.onSubscribe(new NoopSub());
        // Buffered before headers arrive
        okSub.onNext(": keepalive");
        okSub.onNext("data: {\"line\":1}");
        okSub.onNext("data: {\"line\":2}");
        okSub.onNext("");
        assertEquals(0, events.size());

        // Headers commit 200 -> replays preHeaderLines
        okSub.onUpstreamHeaders(200);
        assertEquals(List.of("{\"line\":1}\n{\"line\":2}"), events);

        // Trailing event without final blank line -> flushed on onComplete()
        okSub.onNext("data: [DONE]");
        okSub.onComplete();
        assertEquals(List.of("{\"line\":1}\n{\"line\":2}", "[DONE]"), events);
        assertEquals(1, completes.get());

        // Pre-header 429 gate cancels immediately and emits HTTP error without forwarding data
        List<String> blockedEvents = new ArrayList<>();
        SseLineSubscriber errSub = new SseLineSubscriber(new SseLineSubscriber.StreamEventSink() {
            @Override
            public void onUpstreamHttpError(int statusCode) {
                errorStatus.set(statusCode);
            }

            @Override
            public void onUpstreamSseData(String payload) {
                blockedEvents.add(payload);
            }

            @Override
            public void onUpstreamStreamError(Throwable error) {
            }

            @Override
            public void onUpstreamStreamComplete() {
                completes.incrementAndGet();
            }
        });
        errSub.onSubscribe(new NoopSub());
        errSub.onNext("data: {\"error\":\"rate limit\"}");
        errSub.onNext("");
        errSub.onUpstreamHeaders(429);
        assertEquals(429, errorStatus.get());
        assertTrue(blockedEvents.isEmpty());
    }

    @Test
    void tokenSettlementMathHandlesUsdCostPricingPromptCacheAndReasoningEffort() throws Exception {
        ObjectMapper mapper = new ObjectMapper();

        // 1. OpenAI style: prompt_tokens_details.cached_tokens
        JsonNode openAiUsage = mapper.readTree("""
                {
                  "prompt_tokens": 1000,
                  "completion_tokens": 200,
                  "total_tokens": 1200,
                  "prompt_tokens_details": { "cached_tokens": 603 }
                }
                """);
        ParsedUsage parsedOpenAi = TokenSettlementMath.parseUsage(openAiUsage, 500L);
        assertEquals(1000L, parsedOpenAi.promptTokens());
        assertEquals(603L, parsedOpenAi.cachedInputTokens());
        assertEquals(200L, parsedOpenAi.completionTokens());
        assertEquals(1200L, parsedOpenAi.totalTokens());

        // Pricing: input=$3/1M, cached=$0.30/1M, output=$15/1M
        // uncached=397*3=1191, cached=603*0.3=180.9, output=200*15=3000 -> total=4371.9 / 1e6 = 0.0043719 -> CEIL 0.004372
        BigDecimal cost = TokenSettlementMath.calculateCostUsd(
                parsedOpenAi,
                new BigDecimal("3"),
                new BigDecimal("0.3"),
                new BigDecimal("15"),
                false
        );
        assertEquals(new BigDecimal("0.004372"), cost);
        assertEquals(4372L, TokenSettlementMath.usdToMicro(cost));
        assertEquals(new BigDecimal("0.004372"), TokenSettlementMath.microToUsd(4372L));

        // cachedPrice == null falls back to inputPrice: (1000*3 + 200*15) / 1e6 = 0.006000
        assertEquals(
                new BigDecimal("0.006000"),
                TokenSettlementMath.calculateCostUsd(parsedOpenAi, new BigDecimal("3"), null, new BigDecimal("15"), false)
        );
        // Free model -> 0.000000
        assertEquals(
                TokenSettlementMath.ZERO_USD,
                TokenSettlementMath.calculateCostUsd(parsedOpenAi, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, false)
        );
        // Zero-output cancel -> 0.000000
        assertEquals(
                TokenSettlementMath.ZERO_USD,
                TokenSettlementMath.calculateCostUsd(parsedOpenAi, new BigDecimal("3"), new BigDecimal("0.3"), new BigDecimal("15"), true)
        );

        // 2. DeepSeek style: prompt_cache_hit_tokens
        JsonNode deepSeekUsage = mapper.readTree("""
                {
                  "prompt_tokens": 2000,
                  "completion_tokens": 100,
                  "prompt_cache_hit_tokens": 1500
                }
                """);
        ParsedUsage parsedDs = TokenSettlementMath.parseUsage(deepSeekUsage, 100L);
        assertEquals(1500L, parsedDs.cachedInputTokens());
        assertEquals(2100L, parsedDs.totalTokens());
        // (500*0.55 + 1500*0.14 + 100*2.19) / 1e6 = (275 + 210 + 219) / 1e6 = 0.000704
        assertEquals(
                new BigDecimal("0.000704"),
                TokenSettlementMath.calculateCostUsd(parsedDs, new BigDecimal("0.55"), new BigDecimal("0.14"), new BigDecimal("2.19"), false)
        );

        // 3. Compatible style: cache_read_input_tokens + clamping cached > prompt_tokens
        JsonNode clampedUsage = mapper.readTree("""
                {
                  "prompt_tokens": 400,
                  "completion_tokens": 50,
                  "cache_read_input_tokens": 900
                }
                """);
        ParsedUsage parsedClamped = TokenSettlementMath.parseUsage(clampedUsage, 100L);
        assertEquals(400L, parsedClamped.cachedInputTokens());

        // 4. normalizeDisplayDecimal avoids scientific notation (1E+1 / 0E-6)
        assertEquals("0", TokenSettlementMath.normalizeDisplayDecimal(new BigDecimal("0.000000")).toString());
        assertEquals("10", TokenSettlementMath.normalizeDisplayDecimal(new BigDecimal("10.000000")).toString());
        assertEquals("0.3", TokenSettlementMath.normalizeDisplayDecimal(new BigDecimal("0.300000")).toString());

        // 5. extractReasoningEffort handles top-level, nested, blank and truncation
        assertEquals("high", TokenSettlementMath.extractReasoningEffort(
                mapper.readTree("{\"reasoning_effort\":\" high \"}")));
        assertEquals("xhigh", TokenSettlementMath.extractReasoningEffort(
                mapper.readTree("{\"reasoning\":{\"effort\":\"xhigh\"}}")));
        assertEquals(null, TokenSettlementMath.extractReasoningEffort(
                mapper.readTree("{\"reasoning_effort\":\"   \"}")));
        assertEquals(32, TokenSettlementMath.extractReasoningEffort(
                mapper.readTree("{\"reasoning_effort\":\"" + "a".repeat(50) + "\"}")).length());

        // 6. Zero-output non-billable rule covers caller_cancelled, exec_timeout, and rejected
        assertTrue(TokenSettlementMath.isZeroOutputNonBillable("rejected", 0L));
        assertTrue(TokenSettlementMath.isZeroOutputNonBillable("caller_cancelled", 0L));
        assertTrue(TokenSettlementMath.isZeroOutputNonBillable("exec_timeout", 0L));
        assertTrue(!TokenSettlementMath.isZeroOutputNonBillable("rejected", 1L));
        assertTrue(!TokenSettlementMath.isZeroOutputNonBillable("direct_allow", 0L));
        assertTrue(!TokenSettlementMath.isZeroOutputNonBillable("queued_allow", 0L));
    }

    private static ShoebillProperties testProperties() {
        return new ShoebillProperties(
                new ShoebillProperties.Instance("gw-test", "http://127.0.0.1:8080"),
                new ShoebillProperties.Security("", "internal-secret"),
                new ShoebillProperties.Redis("redis://127.0.0.1:6379", "", 0,
                        500L, 500L, 0, 90_000L, 15_000L, 30_000L, 550L),
                new ShoebillProperties.Pubsub("shoebill:pubsub:config_reload", "shoebill:pubsub:lite_active", 30L),
                new ShoebillProperties.Ratelimiter(
                        new BigDecimal("500"), 600L, 60L, 100L, 600L, 10L, 10_000L, 5L,
                        120_000L, 2_000L, new BigDecimal("0.80"), new BigDecimal("0.50"),
                        60_000L, new BigDecimal("0.10"), 100_000, new BigDecimal("3.2")
                ),
                new ShoebillProperties.Upstream(15_000L, 16, 16),
                new ShoebillProperties.Scheduler(16, 16, 2),
                new ShoebillProperties.RecordWriter(10_000, 50, 15L),
                new ShoebillProperties.Rocketmq("127.0.0.1:8081", "", "", false,
                        "topic_ratelimit_wait", "tag_enqueue", "pg_ratelimit_wait",
                        "cg_ratelimiter_ratelimit_wait_enqueue",
                        "topic_user_quota", "tag_sync", "pg_user_quota",
                        "cg_gateway_user_quota_sync", true, 60L,
                        "topic_ratelimit_verify", "cg_verify_ratelimit_verify_enqueue"),
                new ShoebillProperties.Grafana("", "")
        );
    }

    private static final class NoopSub implements Flow.Subscription {
        @Override
        public void request(long n) {
        }

        @Override
        public void cancel() {
        }
    }
}
