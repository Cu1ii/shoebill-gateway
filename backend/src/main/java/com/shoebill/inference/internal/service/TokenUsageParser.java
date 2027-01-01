package com.shoebill.inference.internal.service;

import com.fasterxml.jackson.databind.JsonNode;

public final class TokenUsageParser {

    private static final int MAX_REASONING_EFFORT_LENGTH = 32;

    private TokenUsageParser() {}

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

    private static long extractRawCachedTokens(JsonNode usageNode) {
        if (usageNode == null || !usageNode.isObject()) {
            return 0L;
        }
        JsonNode details = usageNode.get("prompt_tokens_details");
        if (details != null && details.isObject()) {
            long cached = readPositiveLong(details.get("cached_tokens"));
            if (cached > 0L) return cached;
        }
        long deepSeekCached = readPositiveLong(usageNode.get("prompt_cache_hit_tokens"));
        if (deepSeekCached > 0L) return deepSeekCached;
        return readPositiveLong(usageNode.get("cache_read_input_tokens"));
    }

    private static long readPositiveLong(JsonNode node) {
        if (node != null && node.isNumber()) {
            long val = node.asLong(0L);
            return val > 0L ? val : 0L;
        }
        return 0L;
    }

    private static String readNonBlankText(JsonNode node) {
        if (node == null || !node.isTextual()) return null;
        String trimmed = node.asText().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String truncateEffort(String value) {
        return value.length() > MAX_REASONING_EFFORT_LENGTH
                ? value.substring(0, MAX_REASONING_EFFORT_LENGTH)
                : value;
    }
}
