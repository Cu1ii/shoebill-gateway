package com.shoebill.supplier.internal.extension;

import com.fasterxml.jackson.databind.JsonNode;
import com.shoebill.supplier.dto.SupplierResponse;

/**
 * 上游用量解析工具（支持 OpenAI Chat、DeepSeek 缓存字段、Responses 详情字段及 System One）。
 */
public final class SupplierTokenUsageParser {

    private SupplierTokenUsageParser() {}

    public static SupplierResponse.Usage parseOpenAiChatUsage(
            String attemptId,
            JsonNode usageNode,
            long fallbackInputTokens
    ) {
        if (usageNode == null || !usageNode.isObject()) {
            return null;
        }
        long rawPrompt = readPositiveLong(usageNode.get("prompt_tokens"));
        long promptTokens = rawPrompt > 0L ? rawPrompt : Math.max(0L, fallbackInputTokens);
        long completionTokens = readPositiveLong(usageNode.get("completion_tokens"));
        long rawCached = extractRawCachedTokens(usageNode);
        long cachedInputTokens = Math.min(Math.max(0L, rawCached), promptTokens);
        long reasoningTokens = 0L;
        JsonNode compDetails = usageNode.get("completion_tokens_details");
        if (compDetails != null && compDetails.isObject()) {
            reasoningTokens = readPositiveLong(compDetails.get("reasoning_tokens"));
        }
        return new SupplierResponse.Usage(
                attemptId,
                promptTokens,
                cachedInputTokens,
                completionTokens,
                reasoningTokens,
                true
        );
    }

    public static SupplierResponse.Usage parseResponsesUsage(
            String attemptId,
            JsonNode usageNode,
            long fallbackInputTokens
    ) {
        if (usageNode == null || !usageNode.isObject()) {
            return null;
        }
        long rawInput = readPositiveLong(usageNode.get("input_tokens"));
        long inputTokens = rawInput > 0L ? rawInput : Math.max(0L, fallbackInputTokens);
        long outputTokens = readPositiveLong(usageNode.get("output_tokens"));
        long cachedTokens = 0L;
        JsonNode inDetails = usageNode.get("input_tokens_details");
        if (inDetails != null && inDetails.isObject()) {
            cachedTokens = readPositiveLong(inDetails.get("cached_tokens"));
        }
        cachedTokens = Math.min(Math.max(0L, cachedTokens), inputTokens);
        long reasoningTokens = 0L;
        JsonNode outDetails = usageNode.get("output_tokens_details");
        if (outDetails != null && outDetails.isObject()) {
            reasoningTokens = readPositiveLong(outDetails.get("reasoning_tokens"));
        }
        return new SupplierResponse.Usage(
                attemptId,
                inputTokens,
                cachedTokens,
                outputTokens,
                reasoningTokens,
                true
        );
    }

    public static SupplierResponse.Usage parseSystemOneUsage(
            String attemptId,
            JsonNode usageNode
    ) {
        if (usageNode == null || !usageNode.isObject()) {
            return null;
        }
        long inputTokens = readPositiveLong(usageNode.get("input_tokens"));
        long outputTokens = readPositiveLong(usageNode.get("output_tokens"));
        if (inputTokens == 0L && usageNode.has("prompt_tokens")) {
            inputTokens = readPositiveLong(usageNode.get("prompt_tokens"));
        }
        if (outputTokens == 0L && usageNode.has("completion_tokens")) {
            outputTokens = readPositiveLong(usageNode.get("completion_tokens"));
        }
        return new SupplierResponse.Usage(attemptId, inputTokens, 0L, outputTokens, 0L, true);
    }

    private static long extractRawCachedTokens(JsonNode usageNode) {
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

    public static long readPositiveLong(JsonNode node) {
        if (node != null && node.isNumber()) {
            long val = node.asLong(0L);
            return val > 0L ? val : 0L;
        }
        return 0L;
    }
}
