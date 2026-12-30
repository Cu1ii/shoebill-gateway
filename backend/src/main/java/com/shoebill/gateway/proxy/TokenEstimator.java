package com.shoebill.gateway.proxy;

import com.fasterxml.jackson.databind.JsonNode;
import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingRegistry;
import com.knuddels.jtokkit.api.EncodingType;
import com.shoebill.gateway.config.ShoebillProperties;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class TokenEstimator {

    private final Encoding encoding;
    private final int maxExactChars;
    private final BigDecimal byteDivisor;

    public TokenEstimator(ShoebillProperties properties) {
        EncodingRegistry registry = Encodings.newDefaultEncodingRegistry();
        this.encoding = registry.getEncoding(EncodingType.CL100K_BASE);
        this.maxExactChars = properties.ratelimiter().tokenizerMaxExactChars();
        this.byteDivisor = properties.ratelimiter().tokenEstimateByteDivisor();
    }

    public long estimateTextTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0L;
        }
        if (text.length() <= maxExactChars) {
            return encoding.encode(text).size();
        }
        long utf8Bytes = text.getBytes(StandardCharsets.UTF_8).length;
        return estimateBytesTokens(utf8Bytes);
    }

    public long estimateInputTokens(JsonNode messagesNode) {
        if (messagesNode == null || !messagesNode.isArray() || messagesNode.isEmpty()) {
            return 3L;
        }
        List<String> parts = extractTextParts(messagesNode);
        long structuralOverhead = parts.size() * 4L + 3L;
        if (parts.isEmpty()) {
            return structuralOverhead;
        }
        long totalChars = 0L;
        for (String p : parts) {
            totalChars += p.length();
        }
        if (totalChars <= maxExactChars) {
            long sum = 0L;
            for (String p : parts) {
                if (!p.isEmpty()) {
                    sum += encoding.encode(p).size();
                }
            }
            return sum + structuralOverhead;
        }
        String joined = String.join("", parts);
        long totalUtf8Bytes = joined.getBytes(StandardCharsets.UTF_8).length;
        return estimateBytesTokens(totalUtf8Bytes) + structuralOverhead;
    }

    public long estimateOutputTokens(JsonNode requestRoot, long modelMaxOutputTokens) {
        if (requestRoot != null) {
            JsonNode maxTokens = requestRoot.get("max_tokens");
            if (maxTokens != null && maxTokens.isIntegralNumber() && maxTokens.asLong() > 0L) {
                return maxTokens.asLong();
            }
            JsonNode maxCompTokens = requestRoot.get("max_completion_tokens");
            if (maxCompTokens != null && maxCompTokens.isIntegralNumber() && maxCompTokens.asLong() > 0L) {
                return maxCompTokens.asLong();
            }
        }
        return Math.max(1L, modelMaxOutputTokens);
    }

    public long estimateBytesTokens(long utf8Bytes) {
        if (utf8Bytes <= 0L) {
            return 0L;
        }
        return BigDecimal.valueOf(utf8Bytes)
                .divide(byteDivisor, 0, RoundingMode.CEILING)
                .longValueExact();
    }

    private static List<String> extractTextParts(JsonNode messagesNode) {
        List<String> parts = new ArrayList<>(messagesNode.size());
        for (JsonNode msg : messagesNode) {
            JsonNode content = msg.get("content");
            if (content == null || content.isNull()) {
                parts.add("");
                continue;
            }
            if (content.isTextual()) {
                parts.add(content.asText());
            } else if (content.isArray()) {
                StringBuilder sb = new StringBuilder();
                for (JsonNode item : content) {
                    if (item.isObject()) {
                        JsonNode text = item.get("text");
                        if (text != null && text.isTextual()) {
                            sb.append(text.asText());
                        }
                    }
                }
                parts.add(sb.toString());
            } else {
                parts.add("");
            }
        }
        return parts;
    }
}
