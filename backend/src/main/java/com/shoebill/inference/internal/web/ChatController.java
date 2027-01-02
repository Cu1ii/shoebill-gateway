package com.shoebill.inference.internal.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.shoebill.inference.internal.service.ChatAdmissionService;
import com.shoebill.inference.internal.service.ChatAdmissionService.PrecheckedContext;
import com.shoebill.inference.internal.service.ChatRequestValidator;
import com.shoebill.inference.internal.service.TokenUsageParser;
import com.shoebill.supplier.dto.SupplierModelView;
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

/**
 * OpenAI 兼容的推理入口控制器（挂载于 {@code /v1}），负责模型列表查询与聊天补全请求接入。
 * <p>请求在进入控制器前已由 {@link ServiceQpsFilter} 完成服务级 QPS 入口限流；控制器自身只做请求参数校验、
 * 推理参数提取（如 reasoning effort）、SSE 响应头设置，并将身份鉴权、分组与路由预选、排队准入及流式/非流式
 * 执行全部委托给 {@link ChatAdmissionService}。</p>
 * <p>与 {@code ratelimiter}/{@code supplier} 的衔接边界：控制器不直接操作租约或调用上游，模型可用性来自
 * supplier 目录与 resourcegroup 授权策略（由准入服务查询），具体的并发排队、租约获取与上游转发在准入服务
 * 及其调用的限流门面内完成。</p>
 */
@RestController
@RequestMapping("/v1")
public class ChatController {

    private final ChatAdmissionService admissionService;
    private final ChatRequestValidator requestValidator;

    public ChatController(ChatAdmissionService admissionService, ChatRequestValidator requestValidator) {
        this.admissionService = admissionService;
        this.requestValidator = requestValidator;
    }

    /** 返回当前调用方（按 Authorization 鉴权）所属资源组获授权且处于 active 状态的模型列表。 */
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

    /**
     * 处理聊天补全请求：完成参数校验与身份/路由预检后，按 {@code stream} 分流至流式 SSE 或非流式准入流程；
     * 支持通过 {@code X-Session-Id} 传递会话亲和标识。
     */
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
