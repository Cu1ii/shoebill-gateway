package com.shoebill.gateway.proxy;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Pure BigDecimal helper for parsing upstream usage payloads (including prompt cache hits),
 * computing USD request costs from per-1M-token provider pricing, converting between USD and
 * Redis micro-USD integers, normalizing display decimals, and extracting reasoning effort.
 */
public final class TokenSettlementMath {

    public static final long MICRO_USD_SCALE = 1_000_000L;
    public static final BigDecimal ONE_MILLION = new BigDecimal("1000000");
    public static final BigDecimal ZERO_USD = new BigDecimal("0.000000");
    private static final int MAX_REASONING_EFFORT_LENGTH = 32;

    private TokenSettlementMath() {}

    public record ParsedUsage(
            long promptTokens,
            long cachedInputTokens,
            long completionTokens,
            long totalTokens
    ) {}

    public static ParsedUsage parseUsage(JsonNode usageNode, long fallbackPromptTokens) {
        long rawPrompt = usageNode == null ? 0L : usageNode.path("prompt_tokens").asLong(0L);
        long promptTokens = rawPrompt > 0L ? rawPrompt : Math.max(0L, fallbackPromptTokens);
        long completionTokens = usageNode == null ? 0L : Math.max(0L, usageNode.path("completion_tokens").asLong(0L));
        long rawCached = extractRawCachedTokens(usageNode);
        long cachedInputTokens = Math.min(Math.max(0L, rawCached), promptTokens);
        long rawTotal = usageNode == null ? 0L : usageNode.path("total_tokens").asLong(0L);
        long totalTokens = rawTotal > 0L ? rawTotal : (promptTokens + completionTokens);
        return new ParsedUsage(promptTokens, cachedInputTokens, completionTokens, totalTokens);
    }

    public static BigDecimal calculateCostUsd(
            ParsedUsage usage,
            BigDecimal inputPricePerMillion,
            BigDecimal cachedInputPricePerMillion,
            BigDecimal outputPricePerMillion,
            boolean cancelledWithZeroOutput
    ) {
        if (usage == null || cancelledWithZeroOutput) {
            return ZERO_USD;
        }
        long input = Math.max(0L, usage.promptTokens());
        long cached = Math.min(Math.max(0L, usage.cachedInputTokens()), input);
        long uncached = input - cached;
        long output = Math.max(0L, usage.completionTokens());

        BigDecimal inPrice = normalizeNonNegative(inputPricePerMillion);
        BigDecimal cachedPrice = cachedInputPricePerMillion == null
                ? inPrice
                : normalizeNonNegative(cachedInputPricePerMillion);
        BigDecimal outPrice = normalizeNonNegative(outputPricePerMillion);

        BigDecimal raw = BigDecimal.valueOf(uncached).multiply(inPrice)
                .add(BigDecimal.valueOf(cached).multiply(cachedPrice))
                .add(BigDecimal.valueOf(output).multiply(outPrice));
        if (raw.compareTo(BigDecimal.ZERO) <= 0) {
            return ZERO_USD;
        }
        return raw.divide(ONE_MILLION, 6, RoundingMode.CEILING);
    }

    public static boolean isZeroOutputNonBillable(String disposition, long actualOutputTokens) {
        if (actualOutputTokens > 0L) {
            return false;
        }
        return "caller_cancelled".equals(disposition)
                || "exec_timeout".equals(disposition)
                || "rejected".equals(disposition);
    }

    public static long usdToMicro(BigDecimal usd) {
        if (usd == null || usd.compareTo(BigDecimal.ZERO) <= 0) {
            return 0L;
        }
        return usd.setScale(6, RoundingMode.CEILING)
                .movePointRight(6)
                .longValueExact();
    }

    public static BigDecimal microToUsd(long microUsd) {
        return BigDecimal.valueOf(Math.max(0L, microUsd), 6);
    }

    public static BigDecimal normalizeDisplayDecimal(BigDecimal val) {
        if (val == null || val.compareTo(BigDecimal.ZERO) == 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal stripped = val.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0, RoundingMode.UNNECESSARY) : stripped;
    }

    public static String extractReasoningEffort(JsonNode rootNode) {
        if (rootNode == null || !rootNode.isObject()) {
            return null;
        }
        String direct = readNonBlankText(rootNode.get("reasoning_effort"));
        if (direct != null) {
            return truncateEffort(direct);
        }
        JsonNode reasoning = rootNode.get("reasoning");
        if (reasoning != null && reasoning.isObject()) {
            String nested = readNonBlankText(reasoning.get("effort"));
            if (nested != null) {
                return truncateEffort(nested);
            }
        }
        return null;
    }

    private static BigDecimal normalizeNonNegative(BigDecimal value) {
        if (value == null || value.compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO;
        }
        return value;
    }

    private static String readNonBlankText(JsonNode node) {
        if (node == null || !node.isTextual()) {
            return null;
        }
        String trimmed = node.asText().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String truncateEffort(String value) {
        return value.length() > MAX_REASONING_EFFORT_LENGTH
                ? value.substring(0, MAX_REASONING_EFFORT_LENGTH)
                : value;
    }

    private static long extractRawCachedTokens(JsonNode usageNode) {
        if (usageNode == null || !usageNode.isObject()) {
            return 0L;
        }
        JsonNode details = usageNode.get("prompt_tokens_details");
        if (details != null && details.isObject()) {
            long cached = readPositiveLong(details.get("cached_tokens"));
            if (cached > 0L) {
                return cached;
            }
        }
        long deepSeekCached = readPositiveLong(usageNode.get("prompt_cache_hit_tokens"));
        if (deepSeekCached > 0L) {
            return deepSeekCached;
        }
        return readPositiveLong(usageNode.get("cache_read_input_tokens"));
    }

    private static long readPositiveLong(JsonNode node) {
        if (node != null && node.isNumber()) {
            long val = node.asLong(0L);
            return val > 0L ? val : 0L;
        }
        return 0L;
    }
}
