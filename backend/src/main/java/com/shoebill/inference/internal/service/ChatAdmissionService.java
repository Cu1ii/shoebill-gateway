package com.shoebill.inference.internal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.common.util.CodeGenerator;
import com.shoebill.common.util.TimeFormats;
import com.shoebill.common.web.ApiErrorResponse;
import com.shoebill.common.web.BizException;
import com.shoebill.common.web.DependencyExceptions;
import com.shoebill.consumption.api.UserQuotaApi;
import com.shoebill.identity.dto.AuthenticatedPrincipal;
import com.shoebill.identity.api.IdentityApi;
import com.shoebill.inference.internal.service.InferenceFinalizationService.FinalizationPayload;
import com.shoebill.inference.internal.service.InferenceRouter.RoutedSelection;
import com.shoebill.inference.internal.service.PendingRequest.LocalState;
import com.shoebill.ratelimiter.dto.AcquireCommand;
import com.shoebill.ratelimiter.dto.AcquireDecision;
import com.shoebill.ratelimiter.dto.CancelResult;
import com.shoebill.ratelimiter.api.RateLimiterFacade;
import com.shoebill.reporter.dto.ActiveSlotSnapshot;
import com.shoebill.reporter.api.ShoebillReporter;
import com.shoebill.resourcegroup.dto.GroupModelPolicyView;
import com.shoebill.resourcegroup.api.ResourceGroupApi;
import com.shoebill.resourcegroup.dto.UserGroupView;
import com.shoebill.settings.api.SettingsApi;
import com.shoebill.supplier.dto.ClientProtocol;
import com.shoebill.supplier.api.SupplierCatalogApi;
import com.shoebill.supplier.api.SupplierInvocationApi;
import com.shoebill.supplier.dto.SupplierModelView;
import com.shoebill.supplier.api.SupplierPoolApi;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 聊天请求准入编排服务，负责从身份鉴权、路由预选、限流排队到上游会话启动的完整准入流程。
 * <p>核心流程与不变量：</p>
 * <ul>
 *   <li>预检阶段完成 Bearer 密钥鉴权、用户组解析与模型路由候选选择，并估算输入/输出 Token；预检拒绝会同步落库并记录拒绝原因。</li>
 *   <li>异步准入阶段通过 {@link RateLimiterFacade} 获取许可或入队；依赖不可用或限流拒绝时直接下发终态错误并记录终态事件（Fail-Closed）。</li>
 *   <li>获准或入队的请求封装为 {@link PendingRequest} 与 {@link ChatStreamSession} 注册到注册表，并绑定超时、取消、许可授予与客户端断连回调。</li>
 *   <li>排队期间通过原子状态迁移保证超时、取消、启动回调仅生效一次；排队超时/取消会注销票据、清理活动槽位与定时任务并发布终态。</li>
 * </ul>
 */
@Service
public class ChatAdmissionService {

    private static final Logger log = LoggerFactory.getLogger(ChatAdmissionService.class);

    private final IdentityApi identityApi;
    private final ResourceGroupApi resourceGroupApi;
    private final SupplierCatalogApi supplierCatalogApi;
    private final SupplierPoolApi supplierPoolApi;
    private final SupplierInvocationApi supplierInvocationApi;
    private final UserQuotaApi userQuotaApi;
    private final InferenceRouter router;
    private final InferenceAffinityStore affinityStore;
    private final InferenceFinalizationService finalizationService;
    private final RateLimiterFacade rateLimiterFacade;
    private final TokenEstimator tokenEstimator;
    private final PendingRequestRegistry pendingRequestRegistry;
    private final SettingsApi settingsApi;
    private final ShoebillReporter reporter;
    private final ShoebillProperties properties;
    private final ObjectMapper objectMapper;
    private final ExecutorService admissionExecutor;
    private final ExecutorService streamWriterExecutor;
    private final ScheduledExecutorService heartbeatScheduler;

    public ChatAdmissionService(
            IdentityApi identityApi,
            ResourceGroupApi resourceGroupApi,
            SupplierCatalogApi supplierCatalogApi,
            SupplierPoolApi supplierPoolApi,
            SupplierInvocationApi supplierInvocationApi,
            UserQuotaApi userQuotaApi,
            InferenceRouter router,
            InferenceAffinityStore affinityStore,
            InferenceFinalizationService finalizationService,
            RateLimiterFacade rateLimiterFacade,
            TokenEstimator tokenEstimator,
            PendingRequestRegistry pendingRequestRegistry,
            SettingsApi settingsApi,
            ShoebillReporter reporter,
            ShoebillProperties properties,
            ObjectMapper objectMapper,
            ExecutorService admissionExecutor,
            ExecutorService streamWriterExecutor,
            ScheduledExecutorService heartbeatScheduler
    ) {
        this.identityApi = identityApi;
        this.resourceGroupApi = resourceGroupApi;
        this.supplierCatalogApi = supplierCatalogApi;
        this.supplierPoolApi = supplierPoolApi;
        this.supplierInvocationApi = supplierInvocationApi;
        this.userQuotaApi = userQuotaApi;
        this.router = router;
        this.affinityStore = affinityStore;
        this.finalizationService = finalizationService;
        this.rateLimiterFacade = rateLimiterFacade;
        this.tokenEstimator = tokenEstimator;
        this.pendingRequestRegistry = pendingRequestRegistry;
        this.settingsApi = settingsApi;
        this.reporter = reporter;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.admissionExecutor = admissionExecutor;
        this.streamWriterExecutor = streamWriterExecutor;
        this.heartbeatScheduler = heartbeatScheduler;
    }

    public List<SupplierModelView> listAllowedModels(String authorizationHeader) {
        AuthenticatedPrincipal principal = authenticateOrThrow(authorizationHeader);
        UserGroupView group = resourceGroupApi.getUserGroup(principal.userId());
        List<SupplierModelView> allowed = new ArrayList<>();
        for (GroupModelPolicyView gm : resourceGroupApi.getAuthorizedModels(group.id())) {
            supplierCatalogApi.findByModelId(gm.modelId())
                    .filter(m -> "active".equals(m.status()))
                    .ifPresent(allowed::add);
        }
        return allowed;
    }

    public PrecheckedContext precheckIdentityAndRoute(
            String authorizationHeader,
            String requestedModel,
            String sessionHeader,
            String reasoningEffort,
            JsonNode requestBody
    ) {
        return precheckIdentityAndRoute(authorizationHeader, requestedModel, sessionHeader,
                reasoningEffort, requestBody, ClientProtocol.CHAT);
    }

    /** 鉴权并预检路由候选，生成携带路由选择与亲和性键的准入上下文；失败时记录拒绝终态并抛出异常。 */
    public PrecheckedContext precheckIdentityAndRoute(
            String authorizationHeader,
            String requestedModel,
            String sessionHeader,
            String reasoningEffort,
            JsonNode requestBody,
            ClientProtocol clientProtocol
    ) {
        ClientProtocol effectiveProtocol = clientProtocol == null ? ClientProtocol.CHAT : clientProtocol;
        AuthenticatedPrincipal principal = authenticateOrThrow(authorizationHeader);
        identityApi.touchKeyLastUsed(principal.apiKeyId());
        UserGroupView group = resourceGroupApi.getUserGroup(principal.userId());

        String affinityKey = InferenceAffinityStore.resolveAffinityKey(
                sessionHeader, principal.userCode(), requestedModel);
        long estInput = effectiveProtocol == ClientProtocol.SYSTEM_ONE
                ? tokenEstimator.estimateTextTokens(requestBody == null ? "" : requestBody.toString())
                : tokenEstimator.estimateInputTokens(requestBody.get("messages"));
        long estOutOverride = requestBody.has("max_tokens") || requestBody.has("max_completion_tokens")
                ? tokenEstimator.estimateOutputTokens(requestBody, 1L)
                : 0L;

        try {
            RoutedSelection selection = router.selectCandidate(
                    principal.userId(),
                    group.id(),
                    requestedModel,
                    affinityKey,
                    estInput,
                    estOutOverride,
                    Set.of(),
                    false,
                    effectiveProtocol
            );
            return new PrecheckedContext(
                    CodeGenerator.newUuid(),
                    principal,
                    group,
                    requestedModel,
                    affinityKey,
                    reasoningEffort,
                    selection,
                    TimeFormats.now(),
                    effectiveProtocol
            );
        } catch (BizException ex) {
            String rejectReason = switch (ex.getCode()) {
                case GatewayErrorCodes.MODEL_NOT_FOUND -> "model_not_found";
                case GatewayErrorCodes.MODEL_FORBIDDEN -> "model_forbidden";
                case GatewayErrorCodes.INSUFFICIENT_QUOTA -> "insufficient_quota";
                case GatewayErrorCodes.SINGLE_REQUEST_OVER_TPM -> "single_request_over_tpm";
                case GatewayErrorCodes.CLIENT_PROTOCOL_UNSUPPORTED -> "invalid_request";
                default -> "upstream_error";
            };
            recordRejectedSync(principal, group, requestedModel, reasoningEffort,
                    rejectReason, ex.getHttpStatus(), ex.getCode());
            throw ex;
        }
    }

    public SseEmitter submitStreamAdmission(PrecheckedContext ctx, JsonNode body) {
        long emitterTimeoutMs = Math.max(60_000L, (ctx.selection().model().maxExecSeconds() + 660L) * 1000L);
        SseEmitter emitter = new SseEmitter(emitterTimeoutMs);
        AdmissionSink sink = new AdmissionSink(emitter, null);
        admissionExecutor.execute(() -> runAdmissionSafely(ctx, body, true, sink));
        return emitter;
    }

    public DeferredResult<ResponseEntity<Object>> submitNonStreamAdmission(PrecheckedContext ctx, JsonNode body) {
        long resultTimeoutMs = Math.max(60_000L, (ctx.selection().model().maxExecSeconds() + 660L) * 1000L);
        DeferredResult<ResponseEntity<Object>> deferred = new DeferredResult<>(resultTimeoutMs);
        AdmissionSink sink = new AdmissionSink(null, deferred);
        admissionExecutor.execute(() -> runAdmissionSafely(ctx, body, false, sink));
        return deferred;
    }

    /** 在准入线程池内执行限流申请或入队，注册 PendingRequest 与回调，并按排队/直放分支启动会话或心跳与超时定时器。 */
    private void runAdmissionSafely(
            PrecheckedContext ctx,
            JsonNode body,
            boolean stream,
            AdmissionSink sink
    ) {
        RoutedSelection sel = ctx.selection();
        long waitSec = Math.max(1L, sel.model().maxWaitSeconds());
        long waitMs = waitSec * 1000L;
        long nowMs = System.currentTimeMillis();
        String rawJson;
        try {
            rawJson = objectMapper.writeValueAsString(body);
        } catch (Exception ex) {
            deliverAsyncRejected(ctx, sink, 400, GatewayErrorCodes.INVALID_REQUEST,
                    "Invalid request payload.", "invalid_request", "none");
            return;
        }

        AcquireCommand cmd = new AcquireCommand(
                ctx.requestId(),
                ctx.principal().userId(),
                ctx.group().id(),
                sel.model().id(),
                sel.estTotalTokens(),
                sel.groupPolicy().userConcurrencyLimit(),
                sel.model().totalConcurrency(),
                sel.groupPolicy().capacityPercent(),
                sel.groupPolicy().groupRpm(),
                sel.groupPolicy().groupTpm(),
                sel.groupPolicy().userQueueLimit(),
                waitSec,
                properties.instance().ingressUrl()
        );

        AcquireDecision decision;
        try {
            decision = rateLimiterFacade.acquireOrEnqueueWithPublish(
                    cmd, sel.model().modelCode(), ctx.group().name());
        } catch (Exception ex) {
            if (DependencyExceptions.isDependencyUnavailable(ex)) {
                log.error("Fail-Closed 503 during rate-limit admission for req={}", ctx.requestId(), ex);
                deliverAsyncRejected(ctx, sink, 503, GatewayErrorCodes.DEPENDENCY_UNAVAILABLE,
                        "Service temporarily unavailable, please try again later.", "dependency_unavailable", "none");
            } else {
                log.error("Unexpected error during rate-limit admission for req={}", ctx.requestId(), ex);
                deliverAsyncRejected(ctx, sink, 500, GatewayErrorCodes.INTERNAL_ERROR,
                        "Internal server error.", "upstream_error", "none");
            }
            return;
        }

        if ("REJECTED".equals(decision.decision())) {
            String errCode = decision.errorCode() != null
                    ? decision.errorCode()
                    : GatewayErrorCodes.QUEUE_FULL;
            String rejectReason = GatewayErrorCodes.SINGLE_REQUEST_OVER_TPM.equals(errCode)
                    ? "single_request_over_tpm"
                    : "queue_full";
            deliverAsyncRejected(ctx, sink, 429, errCode,
                    "Rate limit queue rejected: " + rejectReason,
                    rejectReason, decision.triggerCondition());
            return;
        }

        boolean queued = "ENQUEUED".equals(decision.decision());
        String liteTopic = "q_" + ctx.group().id() + "_" + sel.model().id() + "_" + ctx.principal().userId();
        PendingRequest pr = new PendingRequest(
                ctx.requestId(),
                liteTopic,
                decision.lease(),
                sel,
                nowMs,
                nowMs + waitMs,
                queued ? LocalState.QUEUED : LocalState.RUNNING
        );
        pendingRequestRegistry.register(pr);

        ChatStreamSession session = new ChatStreamSession(
                ctx.requestId(),
                ctx.principal(),
                ctx.requestedModel(),
                ctx.affinityKey(),
                ctx.reasoningEffort(),
                body,
                rawJson,
                stream,
                queued,
                queued ? 0L : 0L,
                decision.triggerCondition(),
                pr,
                rateLimiterFacade,
                pendingRequestRegistry,
                supplierPoolApi,
                supplierInvocationApi,
                userQuotaApi,
                router,
                affinityStore,
                finalizationService,
                tokenEstimator,
                settingsApi,
                reporter,
                properties,
                objectMapper,
                admissionExecutor,
                streamWriterExecutor,
                heartbeatScheduler,
                sink.sseEmitter(),
                sink.deferredResult(),
                ctx.clientProtocol()
        );
        pr.attachSession(session);

        AtomicBoolean terminalWritten = new AtomicBoolean(false);
        pr.setHandlers(
                () -> {
                    if (pr.tryTransitionQueuedTo(LocalState.TIMED_OUT) && terminalWritten.compareAndSet(false, true)) {
                        try {
                            rateLimiterFacade.cancelTicket(pr.activeLeaseRequestId(), "TIMED_OUT");
                        } catch (Exception ignored) {
                        }
                        reporter.unregisterActiveSlot(ctx.requestId());
                        pendingRequestRegistry.markFinished(pr);
                        deliverErrorSink(sink, 429, GatewayErrorCodes.QUEUE_TIMEOUT, "Queue wait timeout exceeded.");
                        recordTerminalPreExec(ctx, "rejected", "queue_timeout", decision.triggerCondition(),
                                429, GatewayErrorCodes.QUEUE_TIMEOUT, Math.max(0L, System.currentTimeMillis() - nowMs));
                    }
                },
                () -> {
                    if (pr.tryTransitionQueuedTo(LocalState.CANCELLED) && terminalWritten.compareAndSet(false, true)) {
                        try {
                            CancelResult cr = rateLimiterFacade.cancelTicket(pr.activeLeaseRequestId(), "CANCELLED");
                            log.debug("Cancelled queued ticket {} -> {}", pr.activeLeaseRequestId(), cr.code());
                        } catch (Exception ignored) {
                        }
                        reporter.unregisterActiveSlot(ctx.requestId());
                        pendingRequestRegistry.markFinished(pr);
                        recordTerminalPreExec(ctx, "caller_cancelled", null, decision.triggerCondition(),
                                499, null, Math.max(0L, System.currentTimeMillis() - nowMs));
                    }
                },
                () -> {
                    if (pr.attemptNo() <= 1) {
                        session.startInitialAttempt();
                    } else {
                        session.resumeGrantedFailoverAttempt();
                    }
                }
        );

        bindClientDisconnectCallbacks(sink, pr, session);

        if (queued) {
            reporter.registerActiveSlot(new ActiveSlotSnapshot(
                    ctx.requestId(), ctx.principal().userId(), ctx.principal().username(),
                    ctx.group().id(), ctx.group().name(), sel.model().id(), sel.model().modelCode(), true
            ));
            long hbSec = Math.max(1L, properties.ratelimiter().queueHeartbeatIntervalSeconds());
            ScheduledFuture<?> timeoutFut = heartbeatScheduler.schedule(
                    pr::triggerQueuedTimeout, waitMs, TimeUnit.MILLISECONDS);
            ScheduledFuture<?> hbFut = heartbeatScheduler.scheduleAtFixedRate(
                    () -> sendQueueHeartbeat(sink, pr), hbSec, hbSec, TimeUnit.SECONDS);
            pr.attachQueueTimers(timeoutFut, hbFut);
        } else {
            session.startInitialAttempt();
        }
    }

    private AuthenticatedPrincipal authenticateOrThrow(String authorizationHeader) {
        String token = extractBearer(authorizationHeader);
        Optional<AuthenticatedPrincipal> principal = identityApi.authenticateGatewayKey(token);
        if (principal.isEmpty()) {
            finalizationService.finalizeAndPublish(new FinalizationPayload(
                    CodeGenerator.newUuid(), "", InferenceRouter.SCOPE_AUTO,
                    null, null, null, null, null, null, null, null, null, null,
                    "rejected", "invalid_api_key", null, 401, GatewayErrorCodes.INVALID_API_KEY,
                    0L, 0L, null, false, properties.instance().id(),
                    TimeFormats.now(), TimeFormats.now(), List.of()
            ));
            throw new BizException(401, GatewayErrorCodes.INVALID_API_KEY, "Invalid or disabled API key.");
        }
        return principal.get();
    }

    private void recordRejectedSync(
            AuthenticatedPrincipal principal,
            UserGroupView group,
            String requestedModel,
            String reasoningEffort,
            String rejectReason,
            int httpStatus,
            String errorCode
    ) {
        LocalDateTime now = TimeFormats.now();
        finalizationService.finalizeAndPublish(new FinalizationPayload(
                CodeGenerator.newUuid(),
                requestedModel,
                router.determineScope(requestedModel),
                principal.userId(),
                principal.userCode(),
                principal.username(),
                principal.apiKeyId(),
                principal.apiKeyCode(),
                principal.keyPrefix(),
                group.id(),
                group.groupCode(),
                group.name(),
                reasoningEffort,
                "rejected",
                rejectReason,
                null,
                httpStatus,
                errorCode,
                0L,
                0L,
                null,
                false,
                properties.instance().id(),
                now,
                now,
                List.of()
        ));
    }

    private void recordTerminalPreExec(
            PrecheckedContext ctx,
            String disposition,
            String rejectReason,
            String triggerCondition,
            int httpStatus,
            String errorCode,
            long queueWaitMs
    ) {
        finalizationService.finalizeAndPublish(new FinalizationPayload(
                ctx.requestId(),
                ctx.requestedModel(),
                ctx.selection().schedulingScope(),
                ctx.principal().userId(),
                ctx.principal().userCode(),
                ctx.principal().username(),
                ctx.principal().apiKeyId(),
                ctx.principal().apiKeyCode(),
                ctx.principal().keyPrefix(),
                ctx.group().id(),
                ctx.group().groupCode(),
                ctx.group().name(),
                ctx.reasoningEffort(),
                disposition,
                rejectReason,
                triggerCondition,
                httpStatus,
                errorCode,
                queueWaitMs,
                0L,
                null,
                false,
                properties.instance().id(),
                ctx.createTime(),
                TimeFormats.now(),
                List.of()
        ));
    }

    private void deliverAsyncRejected(
            PrecheckedContext ctx,
            AdmissionSink sink,
            int httpStatus,
            String code,
            String message,
            String rejectReason,
            String triggerCondition
    ) {
        deliverErrorSink(sink, httpStatus, code, message);
        recordTerminalPreExec(ctx, "rejected", rejectReason, triggerCondition, httpStatus, code, 0L);
    }

    private void deliverErrorSink(AdmissionSink sink, int httpStatus, String code, String message) {
        ApiErrorResponse body = ApiErrorResponse.of(code, message);
        if (sink.deferredResult() != null) {
            sink.deferredResult().setResult(ResponseEntity.status(httpStatus).contentType(MediaType.APPLICATION_JSON).body(body));
            return;
        }
        if (sink.sseEmitter() != null) {
            streamWriterExecutor.execute(() -> {
                try {
                    String json = objectMapper.writeValueAsString(body);
                    sink.sseEmitter().send(SseEmitter.event().data(json, MediaType.APPLICATION_JSON));
                    sink.sseEmitter().send(SseEmitter.event().data("[DONE]", MediaType.TEXT_PLAIN));
                    sink.sseEmitter().complete();
                } catch (Exception ignored) {
                }
            });
        }
    }

    private void sendQueueHeartbeat(AdmissionSink sink, PendingRequest pr) {
        if (sink.sseEmitter() == null || pr.currentState() != LocalState.QUEUED) return;
        streamWriterExecutor.execute(() -> {
            try {
                sink.sseEmitter().send(SseEmitter.event().comment("queued"));
            } catch (Exception ex) {
                pr.triggerQueuedCancel();
            }
        });
    }

    private void bindClientDisconnectCallbacks(AdmissionSink sink, PendingRequest pr, ChatStreamSession session) {
        Runnable onAbort = () -> {
            if (pr.currentState() == LocalState.QUEUED) {
                admissionExecutor.execute(pr::triggerQueuedCancel);
            } else if (pr.currentState() == LocalState.RUNNING) {
                admissionExecutor.execute(session::onCallerDisconnected);
            }
        };
        if (sink.sseEmitter() != null) {
            sink.sseEmitter().onCompletion(onAbort);
            sink.sseEmitter().onTimeout(onAbort);
            sink.sseEmitter().onError(err -> onAbort.run());
        }
        if (sink.deferredResult() != null) {
            sink.deferredResult().onCompletion(onAbort);
            sink.deferredResult().onTimeout(onAbort);
            sink.deferredResult().onError(err -> onAbort.run());
        }
    }

    private static String mapRateRejectCode(String reason) {
        if ("single_request_over_tpm".equals(reason)) {
            return GatewayErrorCodes.SINGLE_REQUEST_OVER_TPM;
        }
        return GatewayErrorCodes.QUEUE_FULL;
    }

    private static String extractBearer(String header) {
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        return header.substring(7).trim();
    }

    public record PrecheckedContext(
            String requestId,
            AuthenticatedPrincipal principal,
            UserGroupView group,
            String requestedModel,
            String affinityKey,
            String reasoningEffort,
            RoutedSelection selection,
            LocalDateTime createTime,
            ClientProtocol clientProtocol
    ) {
        public PrecheckedContext(
                String requestId,
                AuthenticatedPrincipal principal,
                UserGroupView group,
                String requestedModel,
                String affinityKey,
                String reasoningEffort,
                RoutedSelection selection,
                LocalDateTime createTime
        ) {
            this(requestId, principal, group, requestedModel, affinityKey,
                    reasoningEffort, selection, createTime, ClientProtocol.CHAT);
        }
    }

    private record AdmissionSink(SseEmitter sseEmitter, DeferredResult<ResponseEntity<Object>> deferredResult) {}
}
