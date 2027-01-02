package com.shoebill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.cola.extension.BizScenario;
import com.alibaba.cola.extension.ExtensionExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.supplier.dto.AuthType;
import com.shoebill.supplier.dto.BillingMode;
import com.shoebill.supplier.dto.ClientProtocol;
import com.shoebill.supplier.dto.CredentialStatus;
import com.shoebill.supplier.dto.SupplierResponse;
import com.shoebill.supplier.dto.UpstreamProtocol;
import com.shoebill.supplier.internal.extension.ApiKeyCredentialAuthExt;
import com.shoebill.supplier.internal.extension.CredentialAuthExtPt;
import com.shoebill.supplier.internal.extension.DefaultEntitlementObserveExt;
import com.shoebill.supplier.internal.extension.EntitlementObserveExtPt;
import com.shoebill.supplier.internal.extension.ExtensionModels.CredentialAuthContext;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamInvokeContext;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamParseState;
import com.shoebill.supplier.internal.extension.OpenAiChatProtocolExt;
import com.shoebill.supplier.internal.extension.SupplierExtensionConfig;
import com.shoebill.supplier.internal.extension.UpstreamProtocolExtPt;
import com.shoebill.supplier.internal.service.SupplierReadRepository.AccountRecord;
import com.shoebill.supplier.internal.service.SupplierReadRepository.CredentialMaterial;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class ColaExtensionRoutingTest {

    @Configuration
    static class TestSupportConfig {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }
    }

    @Test
    void colaExtensionExecutorRoutesAndFallsBackInSpringBootContext() {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext(
                SupplierExtensionConfig.class,
                TestSupportConfig.class,
                OpenAiChatProtocolExt.class,
                ApiKeyCredentialAuthExt.class,
                DefaultEntitlementObserveExt.class
        )) {
            ExtensionExecutor executor = ctx.getBean(ExtensionExecutor.class);
            assertNotNull(executor);

            // Exact protocol route
            UpstreamProtocolExtPt protoExt = executor.execute(
                    UpstreamProtocolExtPt.class, BizScenario.valueOf("OPENAI_CHAT"), ext -> ext);
            assertInstanceOf(OpenAiChatProtocolExt.class, protoExt);

            // Fallback from API_KEY.OPENAI_CHAT -> API_KEY.#defaultUseCase#
            CredentialAuthExtPt authExt = executor.execute(
                    CredentialAuthExtPt.class, BizScenario.valueOf("API_KEY", "OPENAI_CHAT"), ext -> ext);
            assertInstanceOf(ApiKeyCredentialAuthExt.class, authExt);

            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder().uri(URI.create("https://example.com/v1/chat/completions"));
            ProviderRecord prov = new ProviderRecord(1L, "sup_1", "OpenAI", BillingMode.PAY_AS_YOU_GO,
                    AuthType.API_KEY, UpstreamProtocol.OPENAI_CHAT, "https://example.com/v1", true,
                    BigDecimal.ONE, "sup_1", null, BigDecimal.ZERO, 0L, false, "active");
            CredentialMaterial cred = new CredentialMaterial("cred_1", "acc_1", AuthType.API_KEY,
                    "sk-test-123", null, null, null, 1L, CredentialStatus.VALID);
            AccountRecord acc = new AccountRecord(1L, "acc_1", 1L, "sup_1", BillingMode.PAY_AS_YOU_GO,
                    UpstreamProtocol.OPENAI_CHAT, "a1", null, AuthType.API_KEY, "sup_1",
                    100, 100, null, com.shoebill.supplier.dto.AccountHealthStatus.AVAILABLE, null, 0, BigDecimal.ZERO, "active");
            authExt.applyAuth(new CredentialAuthContext(prov, acc, cred, reqBuilder));
            assertEquals("Bearer sk-test-123", reqBuilder.build().headers().firstValue("Authorization").orElse(""));

            // Entitlement default fallback
            EntitlementObserveExtPt entExt = executor.execute(
                    EntitlementObserveExtPt.class, BizScenario.valueOf("ENTITLEMENT", "OPENAI_CHAT"), ext -> ext);
            assertInstanceOf(DefaultEntitlementObserveExt.class, entExt);
        }
    }

    @Test
    void openAiChatProtocolExtParsesSseChunksAndIgnoresRoleOnlyFrames() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        OpenAiChatProtocolExt ext = new OpenAiChatProtocolExt(mapper);
        UpstreamParseState state = new UpstreamParseState("att_1", 10L);

        // Role-only frame emits no content events
        assertTrue(ext.parseStreamEvent("", "{\"choices\":[{\"delta\":{\"role\":\"assistant\"}}]}", state).isEmpty());

        // Reasoning delta
        List<SupplierResponse> r1 = ext.parseStreamEvent(
                "", "{\"choices\":[{\"delta\":{\"reasoning_content\":\"think\"}}]}", state);
        assertEquals(1, r1.size());
        assertInstanceOf(SupplierResponse.ReasoningDelta.class, r1.get(0));
        assertEquals("think", ((SupplierResponse.ReasoningDelta) r1.get(0)).text());

        // Content delta
        List<SupplierResponse> r2 = ext.parseStreamEvent(
                "", "{\"choices\":[{\"delta\":{\"content\":\"hi\"},\"finish_reason\":\"stop\"}]}", state);
        assertEquals(1, r2.size());
        assertEquals("hi", ((SupplierResponse.TextDelta) r2.get(0)).text());
        assertEquals("stop", state.getFinishReason());

        // Usage chunk with cached tokens & reasoning tokens
        List<SupplierResponse> r3 = ext.parseStreamEvent("",
                "{\"choices\":[],\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":20,"
                        + "\"prompt_tokens_details\":{\"cached_tokens\":40},"
                        + "\"completion_tokens_details\":{\"reasoning_tokens\":8}}}", state);
        assertEquals(1, r3.size());
        SupplierResponse.Usage usage = assertInstanceOf(SupplierResponse.Usage.class, r3.get(0));
        assertEquals(100L, usage.inputTokens());
        assertEquals(40L, usage.cachedInputTokens());
        assertEquals(20L, usage.outputTokens());
        assertEquals(8L, usage.reasoningTokens());
        assertTrue(usage.complete());

        // [DONE] marks stream done without fabricating usage
        assertTrue(ext.parseStreamEvent("", "[DONE]", state).isEmpty());
        assertTrue(state.isStreamDone());

        // Non-stream without usage keeps lastUsage null
        UpstreamParseState noUsageState = new UpstreamParseState("att_2", 5L);
        List<SupplierResponse> full = ext.parseFullBody(
                "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"ok\"}}]}", noUsageState);
        assertEquals(1, full.size());
        assertNull(noUsageState.getLastUsage());

        // Request builder targets /chat/completions and enables include_usage on stream
        ProviderRecord prov = new ProviderRecord(1L, "sup_1", "OpenAI", BillingMode.PAY_AS_YOU_GO,
                AuthType.API_KEY, UpstreamProtocol.OPENAI_CHAT, "https://example.com/v1/", true,
                BigDecimal.ONE, "sup_1", null, BigDecimal.ZERO, 0L, false, "active");
        HttpRequest req = ext.buildHttpRequest(new UpstreamInvokeContext(
                "req_1", "att_1", prov, "gpt-4o", null, ClientProtocol.CHAT,
                mapper.readTree("{\"model\":\"gw-gpt\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}"),
                true, "sid:1", Duration.ofSeconds(10)
        )).build();
        assertEquals("https://example.com/v1/chat/completions", req.uri().toString());
    }
}
