package com.shoebill.supplier.internal.extension;

import com.alibaba.cola.extension.Extension;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shoebill.supplier.dto.SupplierResponse;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamErrorResult;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamInvokeContext;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamParseState;
import java.net.URI;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.util.List;

/**
 * OpenAI Responses API 协议适配器（{@code POST {baseUrl}/v1/responses}）。
 */
@Extension(bizId = "OPENAI_RESPONSES")
public class OpenAiResponsesProtocolExt implements UpstreamProtocolExtPt {

    private final ObjectMapper objectMapper;

    public OpenAiResponsesProtocolExt(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public HttpRequest.Builder buildHttpRequest(UpstreamInvokeContext context) {
        ObjectNode body = ResponsesProtocolCodec.convertChatToResponsesBody(
                objectMapper, context.requestBody(), context.upstreamModel(), context.stream(), false);
        String targetUri = OpenAiChatProtocolExt.trimTrailingSlash(context.provider().baseUrl()) + "/v1/responses";
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(targetUri))
                .header("Content-Type", "application/json")
                .header("Accept", context.stream() ? "text/event-stream" : "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(writeJson(body)));
        if (context.timeout() != null && !context.timeout().isNegative() && !context.timeout().isZero()) {
            builder.timeout(context.timeout());
        }
        return builder;
    }

    @Override
    public List<SupplierResponse> parseStreamEvent(String eventName, String dataPayload, UpstreamParseState state) {
        return ResponsesProtocolCodec.parseStreamEvent(objectMapper, eventName, dataPayload, state);
    }

    @Override
    public List<SupplierResponse> parseFullBody(String body, UpstreamParseState state) {
        return ResponsesProtocolCodec.parseFullBody(objectMapper, body, state);
    }

    @Override
    public UpstreamErrorResult classifyError(int statusCode, HttpHeaders headers, String body) {
        return SupplierErrorClassifier.classifyHttp(statusCode, headers, body);
    }

    private String writeJson(ObjectNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed serializing OpenAI Responses request", ex);
        }
    }
}
