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
 * ChatGPT Codex Responses 订阅渠道协议适配器（{@code POST {baseUrl}/backend-api/codex/responses}）。
 * 强制上游 {@code store=false, stream=true}，非流式客户端请求由 {@code inference} 聚合。
 */
@Extension(bizId = "CODEX_RESPONSES")
public class CodexResponsesProtocolExt implements UpstreamProtocolExtPt {

    private final ObjectMapper objectMapper;

    public CodexResponsesProtocolExt(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean forceUpstreamStream(boolean clientStream) {
        return true;
    }

    @Override
    public HttpRequest.Builder buildHttpRequest(UpstreamInvokeContext context) {
        ObjectNode body = ResponsesProtocolCodec.convertChatToResponsesBody(
                objectMapper, context.requestBody(), context.upstreamModel(), true, true);
        String targetUri = OpenAiChatProtocolExt.trimTrailingSlash(context.provider().baseUrl())
                + "/backend-api/codex/responses";
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(targetUri))
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .header("OpenAI-Beta", "responses=experimental")
                .header("originator", "codex_cli_rs")
                .POST(HttpRequest.BodyPublishers.ofString(writeJson(body)));
        if (context.account() != null
                && context.account().externalIdentity() != null
                && !context.account().externalIdentity().isBlank()) {
            builder.header("chatgpt-account-id", context.account().externalIdentity().trim());
        }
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
            throw new IllegalStateException("Failed serializing Codex Responses request", ex);
        }
    }
}
