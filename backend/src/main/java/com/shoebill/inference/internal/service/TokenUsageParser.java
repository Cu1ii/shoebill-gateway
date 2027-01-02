package com.shoebill.inference.internal.service;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 上游响应 Token 用量与推理强度（reasoning_effort）解析工具类。
 * <p>解析用量时保证非负与边界一致：prompt_tokens 缺失或非正时回退到预估输入值；缓存命中 Token 依次兼容
 * prompt_tokens_details.cached_tokens、prompt_cache_hit_tokens、cache_read_input_tokens 字段，
 * 并被约束在 [0, promptTokens] 区间；total_tokens 缺失或非正时取 promptTokens + completionTokens。
 * 推理强度支持顶层 reasoning_effort 或嵌套 reasoning.effort，非空字符串去首尾空白并截断至 32 字符。</p>
 */
public final class TokenUsageParser {

    private static final int MAX_REASONING_EFFORT_LENGTH = 32;

    private TokenUsageParser() {}

    public record ParsedUsage(
            long promptTokens,
            long cachedInputTokens,
            long completionTokens,
            long totalTokens
    ) {}

    /** 解析上游 usage 字段并校正非负与缓存上限边界；缺失有效值时使用回退输入估算或按 prompt+completion 汇总。 */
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
