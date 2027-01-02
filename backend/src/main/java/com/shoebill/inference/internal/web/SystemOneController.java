package com.shoebill.inference.internal.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.shoebill.inference.internal.service.ChatAdmissionService;
import com.shoebill.inference.internal.service.ChatAdmissionService.PrecheckedContext;
import com.shoebill.inference.internal.service.SystemOneRequestValidator;
import com.shoebill.supplier.dto.ClientProtocol;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * TypeSafe Jev System One 客户端入口（仅非流式，与 Chat 共用授权、限流、预算、路由与结算链路）。
 */
@RestController
@RequestMapping("/v1")
public class SystemOneController {

    private final ChatAdmissionService admissionService;
    private final SystemOneRequestValidator validator;

    public SystemOneController(
            ChatAdmissionService admissionService,
            SystemOneRequestValidator validator
    ) {
        this.admissionService = admissionService;
        this.validator = validator;
    }

    @PostMapping("/systemone")
    public Object systemOne(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Session-Id", required = false) String sessionIdHeader,
            @RequestBody JsonNode body
    ) {
        validator.validate(body);
        String requestedModel = body.get("model").asText().trim();
        PrecheckedContext ctx = admissionService.precheckIdentityAndRoute(
                authorization, requestedModel, sessionIdHeader, null, body, ClientProtocol.SYSTEM_ONE);
        return admissionService.submitNonStreamAdmission(ctx, body);
    }
}
