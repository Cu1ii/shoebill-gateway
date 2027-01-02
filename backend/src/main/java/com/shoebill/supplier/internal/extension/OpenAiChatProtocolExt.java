package com.shoebill.supplier.internal.extension;

import com.alibaba.cola.extension.Extension;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shoebill.supplier.dto.SupplierResponse;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamErrorResult;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamInvokeContext;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamParseState;
import java.net.URI;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.List;

/**
 * OpenAI Chat Completions 兼容协议适配器（涵盖 OpenAI Chat、DeepSeek、MiniMax、Kimi Coding Plan）。
 */
@Extension(bizId = "OPENAI_CHAT")
public class OpenAiChatProtocolExt implements UpstreamProtocolExtPt {

    private final ObjectMapper objectMapper;

    public OpenAiChatProtocolExt(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public HttpRequest.Builder buildHttpRequest(UpstreamInvokeContext context) {
        ObjectNode rewritten = copyBodyObject(context.requestBody());
        rewritten.put("model", context.upstreamModel());
        rewritten.put("stream", context.stream());
        if (context.stream()) {
            JsonNode existingOpts = rewritten.get("stream_options");
            ObjectNode streamOpts = (existingOpts != null && existingOpts.isObject())
                    ? ((ObjectNode) existingOpts).deepCopy()
                    : objectMapper.createObjectNode();
            streamOpts.put("include_usage", true);
            rewritten.set("stream_options", streamOpts);
        }
        String bodyJson = writeJson(rewritten);
        String targetUri = trimTrailingSlash(context.provider().baseUrl()) + "/chat/completions";
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(targetUri))
                .header("Content-Type", "application/json")
                .header("Accept", context.stream() ? "text/event-stream" : "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(bodyJson));
        if (context.timeout() != null && !context.timeout().isNegative() && !context.timeout().isZero()) {
            builder.timeout(context.timeout());
        }
        return builder;
    }

    @Override
    public List<SupplierResponse> parseStreamEvent(String eventName, String dataPayload, UpstreamParseState state) {
        if (dataPayload == null || dataPayload.isBlank()) {
            return List.of();
        }
        String trimmed = dataPayload.trim();
        if ("[DONE]".equals(trimmed)) {
            state.markStreamDone();
            return List.of();
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(trimmed);
        } catch (Exception ex) {
            return List.of();
        }
        return parseChatNode(root, state, true);
    }

    @Override
    public List<SupplierResponse> parseFullBody(String body, UpstreamParseState state) {
        if (body == null || body.isBlank()) {
            return List.of();
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(body);
        } catch (Exception ex) {
            throw new IllegalStateException("Invalid JSON response from OpenAI Chat upstream", ex);
        }
        List<SupplierResponse> events = new ArrayList<>(parseChatNode(root, state, false));
        state.markStreamDone();
        return events;
    }

    @Override
    public UpstreamErrorResult classifyError(int statusCode, HttpHeaders headers, String body) {
        return SupplierErrorClassifier.classifyHttp(statusCode, headers, body);
    }

    private List<SupplierResponse> parseChatNode(JsonNode root, UpstreamParseState state, boolean streaming) {
        if (root == null || !root.isObject()) {
            return List.of();
        }
        List<SupplierResponse> events = new ArrayList<>();
        String attemptId = state.attemptId();

        JsonNode choices = root.get("choices");
        if (choices != null && choices.isArray()) {
            for (JsonNode choice : choices) {
                if (!choice.isObject()) {
                    continue;
                }
                JsonNode container = streaming ? choice.get("delta") : choice.get("message");
                if (container != null && container.isObject()) {
                    extractContentEvents(attemptId, container, events);
                }
                JsonNode textNode = choice.get("text");
                if (textNode != null && textNode.isTextual() && !textNode.asText().isEmpty()) {
                    events.add(new SupplierResponse.TextDelta(attemptId, textNode.asText()));
                }
                JsonNode finishNode = choice.get("finish_reason");
                if (finishNode != null && finishNode.isTextual() && !finishNode.asText().isBlank()) {
                    state.setFinishReason(finishNode.asText());
                }
            }
        }

        JsonNode usageNode = root.get("usage");
        if (usageNode != null && usageNode.isObject()) {
            SupplierResponse.Usage usage = SupplierTokenUsageParser.parseOpenAiChatUsage(
                    attemptId, usageNode, state.fallbackInputTokens());
            if (usage != null) {
                state.setLastUsage(usage);
                events.add(usage);
            }
        }
        return events;
    }

    private static void extractContentEvents(String attemptId, JsonNode node, List<SupplierResponse> events) {
        JsonNode reasoningContent = node.get("reasoning_content");
        if (reasoningContent != null && reasoningContent.isTextual() && !reasoningContent.asText().isEmpty()) {
            events.add(new SupplierResponse.ReasoningDelta(attemptId, reasoningContent.asText()));
        }
        JsonNode reasoning = node.get("reasoning");
        if (reasoning != null && reasoning.isTextual() && !reasoning.asText().isEmpty()) {
            events.add(new SupplierResponse.ReasoningDelta(attemptId, reasoning.asText()));
        }
        JsonNode content = node.get("content");
        if (content != null && content.isTextual() && !content.asText().isEmpty()) {
            events.add(new SupplierResponse.TextDelta(attemptId, content.asText()));
        }
        JsonNode toolCalls = node.get("tool_calls");
        if (toolCalls != null && toolCalls.isArray()) {
            int fallbackIndex = 0;
            for (JsonNode tc : toolCalls) {
                if (!tc.isObject()) {
                    continue;
                }
                int idx = tc.has("index") && tc.get("index").isNumber()
                        ? tc.get("index").asInt(fallbackIndex)
                        : fallbackIndex;
                String id = readTextOrNull(tc.get("id"));
                JsonNode fn = tc.get("function");
                String name = fn != null && fn.isObject() ? readTextOrNull(fn.get("name")) : null;
                String args = fn != null && fn.isObject() ? readTextOrNull(fn.get("arguments")) : null;
                if (id != null || name != null || (args != null && !args.isEmpty())) {
                    events.add(new SupplierResponse.ToolCallDelta(attemptId, idx, id, name, args == null ? "" : args));
                }
                fallbackIndex++;
            }
        }
        JsonNode fnCall = node.get("function_call");
        if (fnCall != null && fnCall.isObject() && !fnCall.isEmpty()) {
            String name = readTextOrNull(fnCall.get("name"));
            String args = readTextOrNull(fnCall.get("arguments"));
            events.add(new SupplierResponse.ToolCallDelta(attemptId, 0, null, name, args == null ? "" : args));
        }
    }

    private ObjectNode copyBodyObject(JsonNode body) {
        if (body != null && body.isObject()) {
            return ((ObjectNode) body).deepCopy();
        }
        return objectMapper.createObjectNode();
    }

    private String writeJson(ObjectNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed serializing OpenAI Chat upstream request", ex);
        }
    }

    static String trimTrailingSlash(String baseUrl) {
        String s = baseUrl == null ? "" : baseUrl.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static String readTextOrNull(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        return node.isTextual() ? node.asText() : null;
    }
}
