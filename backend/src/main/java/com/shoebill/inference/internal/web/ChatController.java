package com.shoebill.inference.internal.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.shoebill.inference.internal.service.ChatAdmissionService;
import com.shoebill.inference.internal.service.ChatAdmissionService.PrecheckedContext;
import com.shoebill.inference.internal.service.ChatRequestValidator;
import com.shoebill.inference.internal.service.TokenUsageParser;
import com.shoebill.supplier.SupplierModelView;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1")
public class ChatController {

    private final ChatAdmissionService admissionService;
    private final ChatRequestValidator requestValidator;

    public ChatController(ChatAdmissionService admissionService, ChatRequestValidator requestValidator) {
        this.admissionService = admissionService;
        this.requestValidator = requestValidator;
    }

    @GetMapping(value = "/models", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> listModels(
            @RequestHeader(value = "Authorization", required = false) String authorization
    ) {
        List<SupplierModelView> models = admissionService.listAllowedModels(authorization);
        List<Map<String, Object>> data = models.stream()
                .map(m -> Map.<String, Object>of(
                        "id", m.modelCode(),
                        "supplier_model_code", m.supplierModelCode(),
                        "object", "model",
                        "owned_by", m.supplierName()
                ))
                .toList();
        return Map.of("object", "list", "data", data);
    }

    @PostMapping("/chat/completions")
    public Object chatCompletions(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Session-Id", required = false) String sessionIdHeader,
            @RequestBody JsonNode body,
            HttpServletResponse response
    ) {
        requestValidator.validate(body);
        String requestedModel = body.get("model").asText().trim();
        String reasoningEffort = TokenUsageParser.extractReasoningEffort(body);
        PrecheckedContext ctx = admissionService.precheckIdentityAndRoute(
                authorization, requestedModel, sessionIdHeader, reasoningEffort, body);

        boolean stream = body.has("stream") && body.get("stream").asBoolean(false);
        if (stream) {
            response.setCharacterEncoding("UTF-8");
            response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
            response.setHeader("Cache-Control", "no-cache");
            response.setHeader("X-Accel-Buffering", "no");
            return admissionService.submitStreamAdmission(ctx, body);
        }
        return admissionService.submitNonStreamAdmission(ctx, body);
    }
}
