package com.shoebill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shoebill.supplier.dto.AccountHealthStatus;
import com.shoebill.supplier.dto.AuthType;
import com.shoebill.supplier.dto.BillingMode;
import com.shoebill.supplier.dto.ClientProtocol;
import com.shoebill.supplier.dto.SupplierResponse;
import com.shoebill.supplier.dto.SupplierResponse.ErrorCategory;
import com.shoebill.supplier.dto.SupplierResponse.TerminalStatus;
import com.shoebill.supplier.dto.UpstreamProtocol;
import com.shoebill.supplier.internal.extension.CodexResponsesProtocolExt;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamInvokeContext;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamParseState;
import com.shoebill.supplier.internal.extension.OpenAiResponsesProtocolExt;
import com.shoebill.supplier.internal.extension.ResponsesProtocolCodec;
import com.shoebill.supplier.internal.service.SupplierReadRepository.AccountRecord;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;
import java.math.BigDecimal;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class ResponsesProtocolAdapterTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void convertsChatBodyToResponsesAndSetsCodexHeadersAndFlags() throws Exception {
        JsonNode chatBody = mapper.readTree("""
                {
                  "model": "gpt-5",
                  "max_tokens": 512,
                  "reasoning_effort": "high",
                  "messages": [
                    {"role": "system", "content": "Be concise."},
                    {"role": "user", "content": "Check weather"},
                    {"role": "assistant", "content": "", "tool_calls": [{"id": "call_1", "type": "function", "function": {"name": "weather", "arguments": "{\\"city\\":\\"SH\\"}"}}]},
                    {"role": "tool", "tool_call_id": "call_1", "content": "sunny"}
                  ],
                  "tools": [
                    {"type": "function", "function": {"name": "weather", "description": "get weather", "parameters": {"type": "object"}}}
                  ]
                }
                """);

        ObjectNode codexBody = ResponsesProtocolCodec.convertChatToResponsesBody(mapper, chatBody, "gpt-5-codex", false, true);
        assertEquals("gpt-5-codex", codexBody.path("model").asText());
        assertEquals("Be concise.", codexBody.path("instructions").asText());
        assertEquals(3, codexBody.path("input").size());
        assertEquals("function_call", codexBody.path("input").get(1).path("type").asText());
        assertEquals("function_call_output", codexBody.path("input").get(2).path("type").asText());
        assertEquals("high", codexBody.path("reasoning").path("effort").asText());
        assertEquals("weather", codexBody.path("tools").get(0).path("name").asText());
        assertFalse(codexBody.path("store").asBoolean(true));
        assertTrue(codexBody.path("stream").asBoolean(false));

        ProviderRecord codexProv = new ProviderRecord(2L, "sup_codex", "ChatGPT", BillingMode.SUBSCRIPTION,
                AuthType.OAUTH, UpstreamProtocol.CODEX_RESPONSES, "https://chatgpt.com", true,
                BigDecimal.ONE, "sup_codex", null, BigDecimal.ZERO, 0L, false, "active");
        AccountRecord codexAcc = new AccountRecord(20L, "acc_codex_1", 2L, "sup_codex", BillingMode.SUBSCRIPTION,
                UpstreamProtocol.CODEX_RESPONSES, "pro-1", "acct-uuid-999", AuthType.OAUTH, "sup_codex",
                100, 100, null, AccountHealthStatus.AVAILABLE, null, 0, BigDecimal.ZERO, "active");
        CodexResponsesProtocolExt codexExt = new CodexResponsesProtocolExt(mapper);
        assertTrue(codexExt.forceUpstreamStream(false));

        HttpRequest req = codexExt.buildHttpRequest(new UpstreamInvokeContext(
                "req_1", "att_1", codexProv, "gpt-5-codex", codexAcc, ClientProtocol.CHAT,
                chatBody, true, "u1:s1", Duration.ofSeconds(30)
        )).build();
        assertEquals("https://chatgpt.com/backend-api/codex/responses", req.uri().toString());
        assertEquals("acct-uuid-999", req.headers().firstValue("chatgpt-account-id").orElse(""));
        assertEquals("responses=experimental", req.headers().firstValue("OpenAI-Beta").orElse(""));
        assertEquals("codex_cli_rs", req.headers().firstValue("originator").orElse(""));

        OpenAiResponsesProtocolExt oaExt = new OpenAiResponsesProtocolExt(mapper);
        ProviderRecord oaProv = new ProviderRecord(1L, "sup_oa", "OpenAI", BillingMode.PAY_AS_YOU_GO,
                AuthType.API_KEY, UpstreamProtocol.OPENAI_RESPONSES, "https://api.openai.com", true,
                BigDecimal.ONE, "sup_oa", null, BigDecimal.ZERO, 0L, false, "active");
        HttpRequest oaReq = oaExt.buildHttpRequest(new UpstreamInvokeContext(
                "req_2", "att_2", oaProv, "gpt-5", null, ClientProtocol.CHAT,
                chatBody, false, "u1:s2", Duration.ofSeconds(30)
        )).build();
        assertEquals("https://api.openai.com/v1/responses", oaReq.uri().toString());
    }

    @Test
    void parsesResponsesSseSequenceIntoSemanticSupplierResponsesAndHandlesFailedEvent() {
        OpenAiResponsesProtocolExt ext = new OpenAiResponsesProtocolExt(mapper);
        UpstreamParseState state = new UpstreamParseState("att_r1", 5L);

        assertTrue(ext.parseStreamEvent("response.created", "{\"type\":\"response.created\"}", state).isEmpty());

        List<SupplierResponse> r1 = ext.parseStreamEvent("response.reasoning_summary_text.delta",
                "{\"delta\":\"step 1\"}", state);
        assertEquals("step 1", assertInstanceOf(SupplierResponse.ReasoningDelta.class, r1.get(0)).text());

        List<SupplierResponse> r2 = ext.parseStreamEvent("response.output_text.delta",
                "{\"delta\":\"answer\"}", state);
        assertEquals("answer", assertInstanceOf(SupplierResponse.TextDelta.class, r2.get(0)).text());

        List<SupplierResponse> r3 = ext.parseStreamEvent("response.output_item.added",
                "{\"output_index\":0,\"item\":{\"id\":\"fc_1\",\"type\":\"function_call\",\"call_id\":\"call_abc\",\"name\":\"calc\"}}", state);
        SupplierResponse.ToolCallDelta added = assertInstanceOf(SupplierResponse.ToolCallDelta.class, r3.get(0));
        assertEquals("call_abc", added.id());
        assertEquals("calc", added.name());

        List<SupplierResponse> r4 = ext.parseStreamEvent("response.function_call_arguments.delta",
                "{\"item_id\":\"fc_1\",\"output_index\":0,\"delta\":\"{\\\"x\\\":1}\"}", state);
        SupplierResponse.ToolCallDelta argDelta = assertInstanceOf(SupplierResponse.ToolCallDelta.class, r4.get(0));
        assertEquals("call_abc", argDelta.id());
        assertEquals("{\"x\":1}", argDelta.argumentsDelta());

        List<SupplierResponse> r5 = ext.parseStreamEvent("response.completed",
                "{\"response\":{\"usage\":{\"input_tokens\":100,\"input_tokens_details\":{\"cached_tokens\":30},\"output_tokens\":25,\"output_tokens_details\":{\"reasoning_tokens\":7}}}}", state);
        SupplierResponse.Usage usage = assertInstanceOf(SupplierResponse.Usage.class, r5.get(0));
        assertEquals(100L, usage.inputTokens());
        assertEquals(30L, usage.cachedInputTokens());
        assertEquals(25L, usage.outputTokens());
        assertEquals(7L, usage.reasoningTokens());
        assertEquals("tool_calls", state.getFinishReason());
        assertTrue(state.isStreamDone());

        UpstreamParseState failState = new UpstreamParseState("att_r2", 0L);
        ext.parseStreamEvent("response.failed",
                "{\"response\":{\"error\":{\"code\":\"account_rate_limit\",\"message\":\"too many\"}}}", failState);
        assertNotNull(failState.getTerminalOverride());
        assertEquals(TerminalStatus.FAILED, failState.getTerminalOverride().status());
        assertEquals(ErrorCategory.ACCOUNT_429, failState.getTerminalOverride().category());
    }
}
