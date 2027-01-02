package com.shoebill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.consumption.api.PricingCalculator;
import com.shoebill.supplier.internal.extension.SupplierSseLineSubscriber;
import com.shoebill.inference.internal.service.TokenEstimator;
import com.shoebill.inference.internal.service.TokenUsageParser;
import com.shoebill.inference.internal.service.TokenUsageParser.ParsedUsage;
import com.shoebill.ratelimiter.api.CapacityMath;
import java.math.BigDecimal;
import java.net.http.HttpHeaders;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CoreRateLimitMathAndTokenTest {

    @Test
    void capacityMathUsesStrictBigDecimalStepOrder() {
        assertEquals(12L, CapacityMath.effectiveModelConcurrency(25L, new BigDecimal("0.5")));
        assertEquals(6L, CapacityMath.effectiveGroupConcurrency(25L, new BigDecimal("0.5"), new BigDecimal("50")));
        assertEquals(16L, CapacityMath.effectiveModelConcurrency(20L, new BigDecimal("0.80")));
        assertEquals(12L, CapacityMath.effectiveGroupConcurrency(20L, new BigDecimal("0.80"), new BigDecimal("70")));
        assertEquals(5L, CapacityMath.effectiveGroupConcurrency(20L, new BigDecimal("0.80"), new BigDecimal("30")));
        assertEquals(84L, CapacityMath.groupRate(120L, new BigDecimal("70")));
        assertEquals(0L, CapacityMath.groupRate(null, new BigDecimal("70")));

        BigDecimal recovered = CapacityMath.currentDownscaleFactor(
                new BigDecimal("0.640000"), 1_000L, 121_000L, 60_000L, new BigDecimal("0.10"));
        assertEquals(0, recovered.compareTo(new BigDecimal("0.740000")));
    }

    @Test
    void tokenEstimatorUsesExactJtokkitAndBigDecimalOver100k() throws Exception {
        TokenEstimator estimator = new TokenEstimator(TestFixtures.defaultProperties());
        long shortTokens = estimator.estimateTextTokens("Hello Shoebill Gateway!");
        assertTrue(shortTokens > 0L && shortTokens < 15L);

        String longText = "a".repeat(100_001);
        assertEquals(31_251L, estimator.estimateTextTokens(longText));

        JsonNode messages = new ObjectMapper().readTree(
                "[{\"role\":\"user\",\"content\":\"" + "b".repeat(60_000) + "\"},"
                        + "{\"role\":\"user\",\"content\":\"" + "c".repeat(45_000) + "\"}]"
        );
        assertEquals(32_813L + (2L * 4L + 3L), estimator.estimateInputTokens(messages));
    }

    @Test
    void sseLineSubscriberHandlesPreHeaderGateMultilineErrorBodyAndFlush() {
        List<String> events = new ArrayList<>();
        AtomicInteger errorStatus = new AtomicInteger(0);
        List<String> errorBodies = new ArrayList<>();
        AtomicInteger completes = new AtomicInteger(0);

        SupplierSseLineSubscriber okSub = new SupplierSseLineSubscriber(new SupplierSseLineSubscriber.StreamEventSink() {
            @Override
            public void onUpstreamHttpError(int statusCode, HttpHeaders headers, String errorBody) {
                errorStatus.set(statusCode);
            }

            @Override
            public void onUpstreamSseEvent(String eventName, String payload) {
                events.add(payload);
            }

            @Override
            public void onUpstreamStreamError(Throwable error) {}

            @Override
            public void onUpstreamStreamComplete() {
                completes.incrementAndGet();
            }
        });

        okSub.onSubscribe(new NoopSub());
        okSub.onNext(": keepalive");
        okSub.onNext("data: {\"line\":1}");
        okSub.onNext("data: {\"line\":2}");
        okSub.onNext("");
        assertEquals(0, events.size());

        okSub.onUpstreamHeaders(200, HttpHeaders.of(Map.of(), (k, v) -> true));
        assertEquals(List.of("{\"line\":1}\n{\"line\":2}"), events);

        okSub.onNext("data: [DONE]");
        okSub.onComplete();
        assertEquals(List.of("{\"line\":1}\n{\"line\":2}", "[DONE]"), events);
        assertEquals(1, completes.get());

        List<String> blockedEvents = new ArrayList<>();
        SupplierSseLineSubscriber errSub = new SupplierSseLineSubscriber(new SupplierSseLineSubscriber.StreamEventSink() {
            @Override
            public void onUpstreamHttpError(int statusCode, HttpHeaders headers, String errorBody) {
                errorStatus.set(statusCode);
                errorBodies.add(errorBody);
            }

            @Override
            public void onUpstreamSseEvent(String eventName, String payload) {
                blockedEvents.add(payload);
            }

            @Override
            public void onUpstreamStreamError(Throwable error) {}

            @Override
            public void onUpstreamStreamComplete() {}
        });
        errSub.onSubscribe(new NoopSub());
        errSub.onUpstreamHeaders(429, HttpHeaders.of(Map.of("X-RateLimit-Scope", List.of("account")), (k, v) -> true));
        errSub.onNext("{\"error\":{\"code\":\"account_rate_limit\"}}");
        errSub.onComplete();
        assertEquals(429, errorStatus.get());
        assertTrue(blockedEvents.isEmpty());
        assertTrue(errorBodies.get(0).contains("account_rate_limit"));
    }

    @Test
    void pricingCalculatorAndUsageParserHandleCacheMultiplierAndReasoningEffort() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode openAiUsage = mapper.readTree("""
                {
                  "prompt_tokens": 1000,
                  "completion_tokens": 200,
                  "total_tokens": 1200,
                  "prompt_tokens_details": { "cached_tokens": 603 }
                }
                """);
        ParsedUsage parsed = TokenUsageParser.parseUsage(openAiUsage, 500L);
        assertEquals(1000L, parsed.promptTokens());
        assertEquals(603L, parsed.cachedInputTokens());
        assertEquals(200L, parsed.completionTokens());

        BigDecimal apiCost = PricingCalculator.calculateBaseApiCostUsd(
                parsed.promptTokens(), parsed.cachedInputTokens(), parsed.completionTokens(),
                new BigDecimal("3"), new BigDecimal("0.3"), new BigDecimal("15"));
        assertEquals(new BigDecimal("0.004372"), apiCost);

        // Supplier multiplier 1.5 -> ceil(0.004372 * 1.5) = 0.006558
        assertEquals(new BigDecimal("0.006558"),
                PricingCalculator.calculateUserCostUsd(apiCost, new BigDecimal("1.500000")));
        assertEquals(4372L, PricingCalculator.usdToMicro(apiCost));
        assertEquals(new BigDecimal("0.004372"), PricingCalculator.microToUsd(4372L));

        assertTrue(PricingCalculator.isZeroOutputWaived("caller_cancelled", 0L));
        assertTrue(PricingCalculator.isZeroOutputWaived("exec_timeout", 0L));
        assertTrue(!PricingCalculator.isZeroOutputWaived("caller_cancelled", 1L));

        assertEquals("high", TokenUsageParser.extractReasoningEffort(
                mapper.readTree("{\"reasoning_effort\":\" high \"}")));
        assertEquals("xhigh", TokenUsageParser.extractReasoningEffort(
                mapper.readTree("{\"reasoning\":{\"effort\":\"xhigh\"}}")));
        assertNull(TokenUsageParser.extractReasoningEffort(
                mapper.readTree("{\"reasoning_effort\":\"   \"}")));
    }

    private static final class NoopSub implements Flow.Subscription {
        @Override
        public void request(long n) {}

        @Override
        public void cancel() {}
    }
}
