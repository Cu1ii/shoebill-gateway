package com.shoebill.supplier.internal.extension;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shoebill.supplier.dto.SupplierResponse;
import com.shoebill.supplier.dto.SupplierResponse.ErrorCategory;
import com.shoebill.supplier.dto.SupplierResponse.ImpactScope;
import com.shoebill.supplier.dto.SupplierResponse.Terminal;
import com.shoebill.supplier.dto.SupplierResponse.TerminalStatus;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamParseState;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI Responses / Codex Responses 公共协议编解码器。
 */
public final class ResponsesProtocolCodec {

    private static final String ATTR_TOOL_CALLS_BY_ITEM = "responses_tool_calls_by_item";
    private static final String ATTR_SAW_TOOL_CALL = "responses_saw_tool_call";

    private ResponsesProtocolCodec() {}

    public static ObjectNode convertChatToResponsesBody(
            ObjectMapper mapper,
            JsonNode chatBody,
            String upstreamModel,
            boolean stream,
            boolean codexMode
    ) {
        ObjectNode out = mapper.createObjectNode();
        out.put("model", upstreamModel);

        StringBuilder instructions = new StringBuilder();
        ArrayNode input = mapper.createArrayNode();

        if (chatBody != null && chatBody.isObject()) {
            JsonNode messages = chatBody.get("messages");
            if (messages != null && messages.isArray()) {
                for (JsonNode msg : messages) {
                    if (!msg.isObject()) {
                        continue;
                    }
                    String role = msg.path("role").asText("");
                    if ("system".equals(role) || "developer".equals(role)) {
                        String text = extractTextContent(msg.get("content"));
                        if (!text.isEmpty()) {
                            if (instructions.length() > 0) {
                                instructions.append("\n\n");
                            }
                            instructions.append(text);
                        }
                    } else if ("tool".equals(role)) {
                        ObjectNode fcOut = mapper.createObjectNode();
                        fcOut.put("type", "function_call_output");
                        fcOut.put("call_id", msg.path("tool_call_id").asText(""));
                        fcOut.put("output", extractTextContent(msg.get("content")));
                        input.add(fcOut);
                    } else if ("assistant".equals(role)) {
                        String text = extractTextContent(msg.get("content"));
                        if (!text.isEmpty()) {
                            ObjectNode m = mapper.createObjectNode();
                            m.put("role", "assistant");
                            ArrayNode contentArr = m.putArray("content");
                            contentArr.addObject().put("type", "output_text").put("text", text);
                            input.add(m);
                        }
                        JsonNode toolCalls = msg.get("tool_calls");
                        if (toolCalls != null && toolCalls.isArray()) {
                            for (JsonNode tc : toolCalls) {
                                if (!tc.isObject()) {
                                    continue;
                                }
                                ObjectNode fc = mapper.createObjectNode();
                                fc.put("type", "function_call");
                                fc.put("call_id", tc.path("id").asText(""));
                                JsonNode fn = tc.path("function");
                                fc.put("name", fn.path("name").asText(""));
                                fc.put("arguments", fn.path("arguments").asText(""));
                                input.add(fc);
                            }
                        }
                    } else {
                        ObjectNode m = mapper.createObjectNode();
                        m.put("role", role.isEmpty() ? "user" : role);
                        ArrayNode contentArr = m.putArray("content");
                        contentArr.addObject().put("type", "input_text").put("text", extractTextContent(msg.get("content")));
                        input.add(m);
                    }
                }
            }

            if (chatBody.has("instructions") && chatBody.get("instructions").isTextual()) {
                String explicit = chatBody.get("instructions").asText();
                if (!explicit.isBlank()) {
                    if (instructions.length() > 0) {
                        instructions.insert(0, explicit + "\n\n");
                    } else {
                        instructions.append(explicit);
                    }
                }
            }

            JsonNode tools = chatBody.get("tools");
            if (tools != null && tools.isArray() && !tools.isEmpty()) {
                ArrayNode outTools = out.putArray("tools");
                for (JsonNode t : tools) {
                    if (!t.isObject()) {
                        continue;
                    }
                    if ("function".equals(t.path("type").asText()) && t.has("function") && t.get("function").isObject()) {
                        JsonNode fn = t.get("function");
                        ObjectNode nt = outTools.addObject();
                        nt.put("type", "function");
                        nt.put("name", fn.path("name").asText(""));
                        if (fn.has("description")) {
                            nt.set("description", fn.get("description").deepCopy());
                        }
                        if (fn.has("parameters")) {
                            nt.set("parameters", fn.get("parameters").deepCopy());
                        }
                    } else {
                        outTools.add(t.deepCopy());
                    }
                }
            }

            if (chatBody.has("max_tokens") && chatBody.get("max_tokens").isNumber() && !codexMode) {
                out.put("max_output_tokens", chatBody.get("max_tokens").asLong());
            } else if (chatBody.has("max_completion_tokens") && chatBody.get("max_completion_tokens").isNumber() && !codexMode) {
                out.put("max_output_tokens", chatBody.get("max_completion_tokens").asLong());
            }

            String effort = extractReasoningEffort(chatBody);
            if (effort != null) {
                out.putObject("reasoning").put("effort", effort);
            }

            if (chatBody.has("temperature") && !codexMode) {
                out.set("temperature", chatBody.get("temperature").deepCopy());
            }
        }

        if (instructions.length() > 0) {
            out.put("instructions", instructions.toString());
        } else if (codexMode) {
            out.put("instructions", "");
        }
        out.set("input", input);

        if (codexMode) {
            out.put("store", false);
            out.put("stream", true);
        } else {
            out.put("stream", stream);
        }
        return out;
    }

    public static List<SupplierResponse> parseStreamEvent(
            ObjectMapper mapper,
            String eventName,
            String dataPayload,
            UpstreamParseState state
    ) {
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
            root = mapper.readTree(trimmed);
        } catch (Exception ex) {
            return List.of();
        }
        if (root == null || !root.isObject()) {
            return List.of();
        }
        String type = (eventName != null && !eventName.isBlank())
                ? eventName.trim()
                : root.path("type").asText("");
        if (type.isBlank()) {
            type = root.path("type").asText("");
        }
        String attemptId = state.attemptId();
        List<SupplierResponse> events = new ArrayList<>();

        switch (type) {
            case "response.output_text.delta" -> {
                String delta = root.path("delta").asText("");
                if (!delta.isEmpty()) {
                    events.add(new SupplierResponse.TextDelta(attemptId, delta));
                }
            }
            case "response.reasoning_summary_text.delta", "response.reasoning_text.delta" -> {
                String delta = root.path("delta").asText("");
                if (!delta.isEmpty()) {
                    events.add(new SupplierResponse.ReasoningDelta(attemptId, delta));
                }
            }
            case "response.output_item.added" -> {
                JsonNode item = root.get("item");
                if (item != null && "function_call".equals(item.path("type").asText())) {
                    int idx = root.path("output_index").asInt(0);
                    String itemId = item.path("id").asText("");
                    String callId = item.path("call_id").asText(itemId);
                    String name = item.path("name").asText("");
                    toolCallMap(state).put(itemId.isEmpty() ? ("idx_" + idx) : itemId, new ToolCallRef(idx, callId));
                    state.attributes().put(ATTR_SAW_TOOL_CALL, Boolean.TRUE);
                    events.add(new SupplierResponse.ToolCallDelta(attemptId, idx, callId, name, ""));
                }
            }
            case "response.function_call_arguments.delta" -> {
                String itemId = root.path("item_id").asText("");
                int fallbackIdx = root.path("output_index").asInt(0);
                ToolCallRef ref = toolCallMap(state).get(itemId.isEmpty() ? ("idx_" + fallbackIdx) : itemId);
                int idx = ref != null ? ref.index() : fallbackIdx;
                String callId = ref != null ? ref.callId() : null;
                String delta = root.path("delta").asText("");
                if (!delta.isEmpty()) {
                    state.attributes().put(ATTR_SAW_TOOL_CALL, Boolean.TRUE);
                    events.add(new SupplierResponse.ToolCallDelta(attemptId, idx, callId, null, delta));
                }
            }
            case "response.completed" -> {
                JsonNode usageNode = root.path("response").get("usage");
                if (usageNode != null && usageNode.isObject()) {
                    SupplierResponse.Usage usage = SupplierTokenUsageParser.parseResponsesUsage(
                            attemptId, usageNode, state.fallbackInputTokens());
                    if (usage != null) {
                        state.setLastUsage(usage);
                        events.add(usage);
                    }
                }
                boolean sawTool = Boolean.TRUE.equals(state.attributes().get(ATTR_SAW_TOOL_CALL));
                state.setFinishReason(sawTool ? "tool_calls" : "stop");
                state.markStreamDone();
            }
            case "response.failed", "error" -> {
                JsonNode errNode = "response.failed".equals(type)
                        ? root.path("response").path("error")
                        : root.path("error");
                String code = errNode.path("code").asText("");
                String msg = errNode.path("message").asText("Upstream Responses error");
                ErrorCategory cat = ErrorCategory.UPSTREAM_5XX;
                ImpactScope scope = ImpactScope.SUPPLIER;
                int httpStatus = 502;
                if (code.contains("rate_limit")) {
                    cat = code.contains("account") ? ErrorCategory.ACCOUNT_429 : ErrorCategory.MODEL_429;
                    scope = cat == ErrorCategory.ACCOUNT_429 ? ImpactScope.ACCOUNT : ImpactScope.SUPPLIER;
                    httpStatus = 429;
                } else if (code.contains("quota") || code.contains("usage_limit")) {
                    cat = ErrorCategory.QUOTA_EXHAUSTED;
                    scope = ImpactScope.ACCOUNT;
                    httpStatus = 429;
                } else if (code.contains("auth") || code.contains("invalid_api_key")) {
                    cat = ErrorCategory.AUTH_FAILED;
                    scope = ImpactScope.ACCOUNT;
                    httpStatus = 401;
                }
                state.setTerminalOverride(new Terminal(
                        attemptId, TerminalStatus.FAILED, state.getLastUsage(),
                        true, false, cat, scope, null, httpStatus, state.getFinishReason(), msg
                ));
                state.markStreamDone();
            }
            default -> {
                // 其他生命周期事件（如 created / in_progress / content_part.added）不产生有效输出
            }
        }
        return events;
    }

    public static List<SupplierResponse> parseFullBody(
            ObjectMapper mapper,
            String body,
            UpstreamParseState state
    ) {
        if (body == null || body.isBlank()) {
            return List.of();
        }
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (Exception ex) {
            throw new IllegalStateException("Invalid JSON response from Responses upstream", ex);
        }
        String attemptId = state.attemptId();
        List<SupplierResponse> events = new ArrayList<>();
        boolean sawTool = false;
        int toolIdx = 0;

        JsonNode output = root.get("output");
        if (output != null && output.isArray()) {
            for (JsonNode item : output) {
                if (!item.isObject()) {
                    continue;
                }
                String itemType = item.path("type").asText("");
                if ("reasoning".equals(itemType)) {
                    JsonNode summary = item.get("summary");
                    if (summary != null && summary.isArray()) {
                        for (JsonNode s : summary) {
                            String txt = s.path("text").asText("");
                            if (!txt.isEmpty()) {
                                events.add(new SupplierResponse.ReasoningDelta(attemptId, txt));
                            }
                        }
                    }
                } else if ("message".equals(itemType)) {
                    JsonNode content = item.get("content");
                    if (content != null && content.isArray()) {
                        for (JsonNode c : content) {
                            if ("output_text".equals(c.path("type").asText())) {
                                String txt = c.path("text").asText("");
                                if (!txt.isEmpty()) {
                                    events.add(new SupplierResponse.TextDelta(attemptId, txt));
                                }
                            }
                        }
                    }
                } else if ("function_call".equals(itemType)) {
                    sawTool = true;
                    events.add(new SupplierResponse.ToolCallDelta(
                            attemptId,
                            toolIdx++,
                            item.path("call_id").asText(item.path("id").asText(null)),
                            item.path("name").asText(null),
                            item.path("arguments").asText("")
                    ));
                }
            }
        }

        JsonNode usageNode = root.get("usage");
        if (usageNode != null && usageNode.isObject()) {
            SupplierResponse.Usage usage = SupplierTokenUsageParser.parseResponsesUsage(
                    attemptId, usageNode, state.fallbackInputTokens());
            if (usage != null) {
                state.setLastUsage(usage);
                events.add(usage);
            }
        }
        state.setFinishReason(sawTool ? "tool_calls" : "stop");
        state.markStreamDone();
        return events;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, ToolCallRef> toolCallMap(UpstreamParseState state) {
        return (Map<String, ToolCallRef>) state.attributes()
                .computeIfAbsent(ATTR_TOOL_CALLS_BY_ITEM, k -> new HashMap<String, ToolCallRef>());
    }

    private static String extractTextContent(JsonNode contentNode) {
        if (contentNode == null || contentNode.isNull()) {
            return "";
        }
        if (contentNode.isTextual()) {
            return contentNode.asText();
        }
        if (contentNode.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode part : contentNode) {
                if (part.isObject() && part.has("text") && part.get("text").isTextual()) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(part.get("text").asText());
                } else if (part.isTextual()) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(part.asText());
                }
            }
            return sb.toString();
        }
        return contentNode.toString();
    }

    private static String extractReasoningEffort(JsonNode root) {
        JsonNode direct = root.get("reasoning_effort");
        if (direct != null && direct.isTextual() && !direct.asText().isBlank()) {
            return direct.asText().trim();
        }
        JsonNode nested = root.path("reasoning").get("effort");
        if (nested != null && nested.isTextual() && !nested.asText().isBlank()) {
            return nested.asText().trim();
        }
        return null;
    }

    private record ToolCallRef(int index, String callId) {}
}
