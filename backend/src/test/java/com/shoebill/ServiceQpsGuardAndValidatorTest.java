package com.shoebill;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.gateway.admin.AdminRequestValidator;
import com.shoebill.gateway.admin.AdminRequestValidator.GroupModelAllocationInput;
import com.shoebill.gateway.proxy.ChatRequestValidator;
import com.shoebill.gateway.web.ApiErrorResponse;
import com.shoebill.gateway.web.BizException;
import com.shoebill.ratelimiter.ServiceQpsGuard;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class ServiceQpsGuardAndValidatorTest {

    private final ChatRequestValidator chatValidator = new ChatRequestValidator();
    private final AdminRequestValidator adminValidator = new AdminRequestValidator();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void serviceQpsGuardConstructUpdateAndGetQps() {
        ServiceQpsGuard guard = new ServiceQpsGuard(new BigDecimal("500"));
        assertEquals(new BigDecimal("500"), guard.getCurrentQps());

        guard.updateQps(new BigDecimal("250"));
        assertEquals(new BigDecimal("250"), guard.getCurrentQps());

        assertTrue(guard.tryAcquire());
    }

    @Test
    void serviceQpsGuardRejectsQpsBelowOne() {
        assertThrows(IllegalArgumentException.class,
                () -> new ServiceQpsGuard(new BigDecimal("0.5")));
        assertThrows(IllegalArgumentException.class,
                () -> new ServiceQpsGuard(BigDecimal.ZERO));

        ServiceQpsGuard guard = new ServiceQpsGuard(new BigDecimal("100"));
        assertThrows(IllegalArgumentException.class,
                () -> guard.updateQps(new BigDecimal("0.99")));
        assertEquals(new BigDecimal("100"), guard.getCurrentQps());
    }

    @Test
    void chatRequestValidatorAcceptsValidRequest() throws Exception {
        JsonNode root = objectMapper.readTree(
                "{ \"model\": \"gpt-4.1\", \"messages\": [{\"role\":\"user\",\"content\":\"hi\"}], \"stream\": true }"
        );
        assertDoesNotThrow(() -> chatValidator.validate(root));
    }

    @Test
    void chatRequestValidatorRejectsInvalidRequestsWith100006() throws Exception {
        // missing model
        BizException e1 = assertThrows(BizException.class, () -> chatValidator.validate(
                objectMapper.readTree("{ \"messages\": [{\"role\":\"user\",\"content\":\"hi\"}] }")));
        assertEquals("100006", e1.getCode());

        // empty messages
        BizException e2 = assertThrows(BizException.class, () -> chatValidator.validate(
                objectMapper.readTree("{ \"model\": \"gpt-4.1\", \"messages\": [] }")));
        assertEquals("100006", e2.getCode());

        // non-boolean stream
        BizException e3 = assertThrows(BizException.class, () -> chatValidator.validate(
                objectMapper.readTree("{ \"model\": \"gpt-4.1\", \"messages\": [{\"role\":\"user\",\"content\":\"hi\"}], \"stream\": \"true\" }")));
        assertEquals("100006", e3.getCode());

        // non-positive max_tokens
        BizException e4 = assertThrows(BizException.class, () -> chatValidator.validate(
                objectMapper.readTree("{ \"model\": \"gpt-4.1\", \"messages\": [{\"role\":\"user\",\"content\":\"hi\"}], \"max_tokens\": 0 }")));
        assertEquals("100006", e4.getCode());
        BizException e5 = assertThrows(BizException.class, () -> chatValidator.validate(
                objectMapper.readTree("{ \"model\": \"gpt-4.1\", \"messages\": [{\"role\":\"user\",\"content\":\"hi\"}], \"max_tokens\": -5 }")));
        assertEquals("100006", e5.getCode());
    }

    @Test
    void adminRequestValidatorGroupAllocationPercentRules() {
        List<GroupModelAllocationInput> valid = List.of(
                new GroupModelAllocationInput(1L, new BigDecimal("50"), 10L, 100L),
                new GroupModelAllocationInput(2L, new BigDecimal("50"), 10L, 100L)
        );
        assertDoesNotThrow(() -> adminValidator.validateGroupModelAllocations(100L, valid));

        List<GroupModelAllocationInput> exceeded = List.of(
                new GroupModelAllocationInput(1L, new BigDecimal("60"), 10L, 100L),
                new GroupModelAllocationInput(2L, new BigDecimal("50"), 10L, 100L)
        );
        BizException exceededEx = assertThrows(BizException.class,
                () -> adminValidator.validateGroupModelAllocations(100L, exceeded));
        assertEquals("400002", exceededEx.getCode());

        BizException zeroEx = assertThrows(BizException.class,
                () -> adminValidator.validateGroupModelAllocations(100L, List.of(
                        new GroupModelAllocationInput(1L, BigDecimal.ZERO, 10L, 100L))));
        assertEquals("400001", zeroEx.getCode());

        BizException overHundredEx = assertThrows(BizException.class,
                () -> adminValidator.validateGroupModelAllocations(100L, List.of(
                        new GroupModelAllocationInput(1L, new BigDecimal("101"), 10L, 100L))));
        assertEquals("400001", overHundredEx.getCode());
    }

    @Test
    void adminRequestValidatorModelPricingAndUserUsdQuotaRules() {
        // Valid model prices (up to 6 decimals, zero allowed) and valid USD quota (including $1 baseline)
        assertDoesNotThrow(() -> adminValidator.validateModelUpsert(
                "gpt-4.1", "openai/gpt-4.1", 1L, 10L, null, null, 5L, 4096L, 600L, 60L,
                new BigDecimal("2"), new BigDecimal("0.5"), new BigDecimal("8"), "active"));
        assertDoesNotThrow(() -> adminValidator.validateUserCreate("alice", 1L, "5h", BigDecimal.ONE));
        assertDoesNotThrow(() -> adminValidator.validateUserCreate("bob", 1L, "1w", null));

        // Negative price / > 6 decimals rejected
        assertEquals("400001", assertThrows(BizException.class, () -> adminValidator.validateModelUpsert(
                "gpt-4.1", "openai/gpt-4.1", 1L, 10L, null, null, 5L, 4096L, 600L, 60L,
                new BigDecimal("-0.1"), BigDecimal.ZERO, BigDecimal.ONE, "active")).getCode());
        assertEquals("400001", assertThrows(BizException.class, () -> adminValidator.validateModelUpsert(
                "gpt-4.1", "openai/gpt-4.1", 1L, 10L, null, null, 5L, 4096L, 600L, 60L,
                new BigDecimal("1.1234567"), BigDecimal.ZERO, BigDecimal.ONE, "active")).getCode());

        // User quota <= 0, > 6 decimals, or > 1,000,000,000 USD rejected
        assertEquals("400001", assertThrows(BizException.class,
                () -> adminValidator.validateUserCreate("alice", 1L, "5h", BigDecimal.ZERO)).getCode());
        assertEquals("400001", assertThrows(BizException.class,
                () -> adminValidator.validateUserCreate("alice", 1L, "5h", new BigDecimal("0.0000001"))).getCode());
        assertEquals("400001", assertThrows(BizException.class,
                () -> adminValidator.validateUserCreate("alice", 1L, "5h", new BigDecimal("1000000001"))).getCode());
    }

    @Test
    void apiErrorResponseSerializationHasNoTypeField() throws Exception {
        ApiErrorResponse normal = ApiErrorResponse.of("500001", "dependency unavailable");
        String normalJson = objectMapper.writeValueAsString(normal);
        assertFalse(normalJson.contains("\"type\""), "normal response must not contain type field: " + normalJson);
        JsonNode normalNode = objectMapper.readTree(normalJson);
        assertNotNull(normalNode.get("error"));
        assertEquals("500001", normalNode.get("error").get("code").asText());
        assertNull(normalNode.get("type"));
        assertNull(normalNode.get("error").get("type"));

        ApiErrorResponse quota = ApiErrorResponse.insufficientQuota(
                "100005", "insufficient quota", new BigDecimal("0.000000"), "2026-12-29 06:00:00");
        String quotaJson = objectMapper.writeValueAsString(quota);
        assertFalse(quotaJson.contains("\"type\""), "quota response must not contain type field: " + quotaJson);
        JsonNode quotaNode = objectMapper.readTree(quotaJson);
        JsonNode errorNode = quotaNode.get("error");
        assertNotNull(errorNode);
        assertEquals("100005", errorNode.get("code").asText());
        assertTrue(errorNode.has("remaining_quota_usd"));
        assertEquals(0, BigDecimal.ZERO.compareTo(errorNode.get("remaining_quota_usd").decimalValue()));
        assertTrue(errorNode.has("reset_time"));
        assertEquals("2026-12-29 06:00:00", errorNode.get("reset_time").asText());
    }
}
