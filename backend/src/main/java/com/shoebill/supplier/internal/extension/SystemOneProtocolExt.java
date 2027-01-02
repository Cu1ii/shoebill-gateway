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
 * TypeSafe Jev System One 协议适配器（{@code POST {baseUrl}/v1/systemone}，仅非流式）。
 */
@Extension(bizId = "SYSTEM_ONE")
public class SystemOneProtocolExt implements UpstreamProtocolExtPt {

    private final ObjectMapper objectMapper;

    public SystemOneProtocolExt(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean forceUpstreamStream(boolean clientStream) {
        return false;
    }

    @Override
    public HttpRequest.Builder buildHttpRequest(UpstreamInvokeContext context) {
        ObjectNode body = (context.requestBody() != null && context.requestBody().isObject())
                ? ((ObjectNode) context.requestBody()).deepCopy()
                : objectMapper.createObjectNode();
        body.put("model", context.upstreamModel());
        body.remove("stream");
        String targetUri = OpenAiChatProtocolExt.trimTrailingSlash(context.provider().baseUrl()) + "/v1/systemone";
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(targetUri))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(writeJson(body)));
        if (context.timeout() != null && !context.timeout().isNegative() && !context.timeout().isZero()) {
            builder.timeout(context.timeout());
        }
        return builder;
    }

    @Override
    public List<SupplierResponse> parseStreamEvent(String eventName, String dataPayload, UpstreamParseState state) {
        return List.of();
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
            throw new IllegalStateException("Invalid JSON response from System One upstream", ex);
        }
        List<SupplierResponse> events = new ArrayList<>();
        String attemptId = state.attemptId();
        JsonNode answers = root.get("answers");
        if (answers != null && answers.isObject() && !answers.isEmpty()) {
            events.add(new SupplierResponse.FirstValidOutput(attemptId));
            events.add(new SupplierResponse.StructuredResult(attemptId, root));
        } else if (root.isObject() && !root.isEmpty()) {
            events.add(new SupplierResponse.StructuredResult(attemptId, root));
        }
        JsonNode usageNode = root.get("usage");
        if (usageNode != null && usageNode.isObject()) {
            SupplierResponse.Usage usage = SupplierTokenUsageParser.parseSystemOneUsage(attemptId, usageNode);
            if (usage != null) {
                state.setLastUsage(usage);
                events.add(usage);
            }
        }
        state.setFinishReason("stop");
        state.markStreamDone();
        return events;
    }

    @Override
    public UpstreamErrorResult classifyError(int statusCode, HttpHeaders headers, String body) {
        return SupplierErrorClassifier.classifyHttp(statusCode, headers, body);
    }

    private String writeJson(ObjectNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed serializing System One upstream request", ex);
        }
    }
}
