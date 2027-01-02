package com.shoebill.inference.internal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.common.util.CodeGenerator;
import com.shoebill.common.util.TimeFormats;
import com.shoebill.common.web.ApiErrorResponse;
import com.shoebill.consumption.dto.TokenUsageRecorded.AttemptUsage;
import com.shoebill.consumption.api.UserQuotaApi;
import com.shoebill.consumption.dto.UserQuotaReserveResult;
import com.shoebill.identity.dto.AuthenticatedPrincipal;
import com.shoebill.inference.internal.service.InferenceFinalizationService.FinalizationPayload;
import com.shoebill.inference.internal.service.InferenceRouter.RoutedSelection;
import com.shoebill.ratelimiter.dto.AcquireCommand;
import com.shoebill.ratelimiter.dto.AcquireDecision;
import com.shoebill.ratelimiter.dto.LeaseHandle;
import com.shoebill.ratelimiter.api.RateLimiterFacade;
import com.shoebill.reporter.dto.ActiveSlotSnapshot;
import com.shoebill.reporter.api.ShoebillReporter;
import com.shoebill.settings.api.SettingsApi;
import com.shoebill.supplier.dto.AcquiredResourceHandle;
import com.shoebill.supplier.dto.ClientProtocol;
import com.shoebill.supplier.api.SupplierInvocationApi;
import com.shoebill.supplier.api.SupplierInvocationApi.SupplierInvocation;
import com.shoebill.supplier.api.SupplierPoolApi;
import com.shoebill.supplier.dto.SupplierRequest;
import com.shoebill.supplier.dto.SupplierResourceFeedbackEvent;
import com.shoebill.supplier.dto.SupplierResponse;
import com.shoebill.supplier.dto.SupplierResponse.ErrorCategory;
import com.shoebill.supplier.dto.SupplierResponse.Terminal;
import com.shoebill.supplier.dto.SupplierResponse.TerminalStatus;
import com.shoebill.supplier.dto.SupplierResponse.Usage;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 单个推理请求的客户端协议编码、生命周期与有限 Failover 会话。
 * 仅提交 {@link SupplierRequest} 并消费 {@link SupplierResponse}；
 * 收到 {@link SupplierResponse.FirstValidOutput} 时立即锁定禁止切换。
 */
public class ChatStreamSession {

    private static final Logger log = LoggerFactory.getLogger(ChatStreamSession.class);

    private final String requestId;
    private final AuthenticatedPrincipal principal;
    private final String requestedModel;
    private final String affinityKey;
    private final String reasoningEffort;
    private final JsonNode requestBody;
    private final String rawRequestJson;
    private final boolean stream;
    private final ClientProtocol requestProtocol;
    private final boolean queuedAllow;
    private final long queueWaitMs;
    private final String triggerCondition;
    private final PendingRequest pendingRequest;

    private final RateLimiterFacade rateLimiterFacade;
    private final PendingRequestRegistry pendingRequestRegistry;
    private final SupplierPoolApi supplierPoolApi;
    private final SupplierInvocationApi supplierInvocationApi;
    private final UserQuotaApi userQuotaApi;
    private final InferenceRouter router;
    private final InferenceAffinityStore affinityStore;
    private final InferenceFinalizationService finalizationService;
    private final TokenEstimator tokenEstimator;
    private final SettingsApi settingsApi;
    private final ShoebillReporter reporter;
    private final ShoebillProperties properties;
    private final ObjectMapper objectMapper;
    private final ExecutorService admissionExecutor;
    private final ExecutorService streamWriterExecutor;
    private final ScheduledExecutorService heartbeatScheduler;
    private final SseEmitter sseEmitter;
    private final DeferredResult<ResponseEntity<Object>> deferredResult;

    private final long createTimeMs;
    private final LocalDateTime createTime;
    private final long createdEpochSec;
    private final long execDeadlineMs;
    private final int maxAttempts;
    private final Set<String> excludedAccountCodes = Collections.synchronizedSet(new LinkedHashSet<>());
    private final List<AttemptUsage> completedAttempts = Collections.synchronizedList(new ArrayList<>());

    private final AtomicBoolean finalized = new AtomicBoolean(false);
    private final AtomicBoolean clientDelivered = new AtomicBoolean(false);
    private final AtomicBoolean anyFirstTokenReceived = new AtomicBoolean(false);
    private final AtomicBoolean callerCancelled = new AtomicBoolean(false);
    private final AtomicBoolean execTimedOut = new AtomicBoolean(false);

    private volatile AttemptContext activeAttempt;
    private volatile ScheduledFuture<?> execTimeoutFuture;
    private volatile ScheduledFuture<?> hardCapFuture;

    public ChatStreamSession(
            String requestId,
            AuthenticatedPrincipal principal,
            String requestedModel,
            String affinityKey,
            String reasoningEffort,
            JsonNode requestBody,
            String rawRequestJson,
            boolean stream,
            boolean queuedAllow,
            long queueWaitMs,
            String triggerCondition,
            PendingRequest pendingRequest,
            RateLimiterFacade rateLimiterFacade,
            PendingRequestRegistry pendingRequestRegistry,
            SupplierPoolApi supplierPoolApi,
            SupplierInvocationApi supplierInvocationApi,
            UserQuotaApi userQuotaApi,
            InferenceRouter router,
            InferenceAffinityStore affinityStore,
            InferenceFinalizationService finalizationService,
            TokenEstimator tokenEstimator,
            SettingsApi settingsApi,
            ShoebillReporter reporter,
            ShoebillProperties properties,
            ObjectMapper objectMapper,
            ExecutorService admissionExecutor,
            ExecutorService streamWriterExecutor,
            ScheduledExecutorService heartbeatScheduler,
            SseEmitter sseEmitter,
            DeferredResult<ResponseEntity<Object>> deferredResult
    ) {
        this(requestId, principal, requestedModel, affinityKey, reasoningEffort,
                requestBody, rawRequestJson, stream, queuedAllow, queueWaitMs, triggerCondition,
                pendingRequest, rateLimiterFacade, pendingRequestRegistry, supplierPoolApi,
                supplierInvocationApi, userQuotaApi, router, affinityStore, finalizationService,
                tokenEstimator, settingsApi, reporter, properties, objectMapper,
                admissionExecutor, streamWriterExecutor, heartbeatScheduler,
                sseEmitter, deferredResult, ClientProtocol.CHAT);
    }

    public ChatStreamSession(
            String requestId,
            AuthenticatedPrincipal principal,
            String requestedModel,
            String affinityKey,
            String reasoningEffort,
            JsonNode requestBody,
            String rawRequestJson,
            boolean stream,
            boolean queuedAllow,
            long queueWaitMs,
            String triggerCondition,
            PendingRequest pendingRequest,
            RateLimiterFacade rateLimiterFacade,
            PendingRequestRegistry pendingRequestRegistry,
            SupplierPoolApi supplierPoolApi,
            SupplierInvocationApi supplierInvocationApi,
            UserQuotaApi userQuotaApi,
            InferenceRouter router,
            InferenceAffinityStore affinityStore,
            InferenceFinalizationService finalizationService,
            TokenEstimator tokenEstimator,
            SettingsApi settingsApi,
            ShoebillReporter reporter,
            ShoebillProperties properties,
            ObjectMapper objectMapper,
            ExecutorService admissionExecutor,
            ExecutorService streamWriterExecutor,
            ScheduledExecutorService heartbeatScheduler,
            SseEmitter sseEmitter,
            DeferredResult<ResponseEntity<Object>> deferredResult,
            ClientProtocol requestProtocol
    ) {
        this.requestId = requestId;
        this.principal = principal;
        this.requestedModel = requestedModel;
        this.affinityKey = affinityKey;
        this.reasoningEffort = reasoningEffort;
        this.requestBody = requestBody;
        this.rawRequestJson = rawRequestJson;
        this.stream = stream;
        this.requestProtocol = requestProtocol == null ? ClientProtocol.CHAT : requestProtocol;
        this.queuedAllow = queuedAllow;
        this.queueWaitMs = queueWaitMs;
        this.triggerCondition = triggerCondition;
        this.pendingRequest = pendingRequest;
        this.rateLimiterFacade = rateLimiterFacade;
        this.pendingRequestRegistry = pendingRequestRegistry;
        this.supplierPoolApi = supplierPoolApi;
        this.supplierInvocationApi = supplierInvocationApi;
        this.userQuotaApi = userQuotaApi;
        this.router = router;
        this.affinityStore = affinityStore;
        this.finalizationService = finalizationService;
        this.tokenEstimator = tokenEstimator;
        this.settingsApi = settingsApi;
        this.reporter = reporter;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.admissionExecutor = admissionExecutor;
        this.streamWriterExecutor = streamWriterExecutor;
        this.heartbeatScheduler = heartbeatScheduler;
        this.sseEmitter = sseEmitter;
        this.deferredResult = deferredResult;
        this.createTimeMs = pendingRequest.createTimeMs();
        this.createTime = TimeFormats.fromEpochMs(this.createTimeMs);
        this.createdEpochSec = this.createTimeMs / 1000L;
        long maxExecSec = Math.max(1L, pendingRequest.activeSelection().model().maxExecSeconds());
        this.execDeadlineMs = System.currentTimeMillis() + maxExecSec * 1000L;
        this.maxAttempts = Math.max(1, settingsApi.current().maxAttempts());
    }

    public void startInitialAttempt() {
        long remainMs = Math.max(10L, execDeadlineMs - System.currentTimeMillis());
        this.execTimeoutFuture = heartbeatScheduler.schedule(
                this::onExecTimeout, remainMs, TimeUnit.MILLISECONDS);
        dispatchAttempt(pendingRequest.activeSelection(), pendingRequest.lease(), pendingRequest.attemptNo());
    }

    public void resumeGrantedFailoverAttempt() {
        dispatchAttempt(pendingRequest.activeSelection(), pendingRequest.lease(), pendingRequest.attemptNo());
    }

    private void dispatchAttempt(RoutedSelection selection, LeaseHandle lease, int attemptNo) {
        if (finalized.get() || callerCancelled.get() || execTimedOut.get()) {
            releaseRateLeaseQuietly(lease, 0L);
            return;
        }
        if (System.currentTimeMillis() >= execDeadlineMs) {
            releaseRateLeaseQuietly(lease, 0L);
            finishAsExecTimeout();
            return;
        }

        String attemptId = CodeGenerator.newCode("att");
        LocalDateTime attStart = TimeFormats.now();
        AttemptContext ctx = new AttemptContext(attemptId, attemptNo, selection, lease, attStart);
        this.activeAttempt = ctx;

        try {
            rateLimiterFacade.registerFormalLease(lease);
        } catch (Exception ignored) {
        }
        reporter.registerActiveSlot(new ActiveSlotSnapshot(
                requestId, principal.userId(), principal.username(),
                selection.groupPolicy().groupId(), selection.groupPolicy().groupName(),
                selection.model().id(), selection.model().modelCode(), false
        ));

        // 1. 原子预留用户美元预算
        String userResId = CodeGenerator.newCode("ures");
        BigDecimal estUserCost = supplierPoolApi.estimateUserCostUsd(
                selection.model().id(), selection.estInputTokens(), selection.estOutputTokens());
        UserQuotaReserveResult uRes = userQuotaApi.reserve(principal.userId(), userResId, estUserCost);
        if (!uRes.reserved()) {
            cleanupBeforeSend(ctx);
            recordAbortedAttempt(ctx, "ABORTED_PRE_SEND", "insufficient_quota", null, null, null, true);
            deliverHttpError(403, GatewayErrorCodes.INSUFFICIENT_QUOTA,
                    "User spending quota exceeded.", uRes.remainingQuotaUsd(), uRes.resetTime());
            finalizeRequest("rejected", "insufficient_quota", 403, GatewayErrorCodes.INSUFFICIENT_QUOTA, null, false);
            return;
        }
        ctx.userReservationId = userResId;
        ctx.quotaWindowStartTime = uRes.windowStartTime();

        // 2. 复核共享健康状态并原子预留供应商资源（含按量余额预留）
        AcquiredResourceHandle resHandle = supplierPoolApi.acquireResource(
                selection.model().id(), selection.account().accountCode(),
                attemptId, selection.estInputTokens(), selection.estOutputTokens()
        );
        if (!resHandle.acquired()) {
            userQuotaApi.releaseReservation(principal.userId(), userResId);
            ctx.userReservationId = null;
            cleanupBeforeSend(ctx);
            excludedAccountCodes.add(selection.account().accountCode());
            recordAbortedAttempt(ctx, "ABORTED_PRE_SEND", resHandle.failureReason(), null, null, null, true);
            tryFailoverOrTerminate(ctx, ErrorCategory.CREDENTIAL_UNAVAILABLE, 503,
                    GatewayErrorCodes.NO_AVAILABLE_UPSTREAM, "upstream_error", true);
            return;
        }
        ctx.supplierReservationId = resHandle.reservationId();
        ctx.acquiredHandle = resHandle;

        // 3. 构造单次上游调用契约（按用户隔离会话亲和标识）
        String isolatedAffinity = principal.userId() + ":" + (affinityKey == null ? "" : affinityKey);
        SupplierRequest supplierRequest = new SupplierRequest(
                requestId,
                attemptId,
                selection.model().supplierCode(),
                selection.model().modelCode(),
                selection.account().accountCode(),
                resHandle.reservationId(),
                Instant.ofEpochMilli(execDeadlineMs),
                isolatedAffinity,
                requestProtocol,
                requestBody,
                stream
        );
        ctx.invocation = supplierInvocationApi.invoke(supplierRequest, event -> onSupplierEvent(ctx, event));
    }

    private void onSupplierEvent(AttemptContext ctx, SupplierResponse event) {
        if (event == null || ctx.finished.get()) {
            return;
        }
        switch (event) {
            case SupplierResponse.Started ignored -> {
                // 等待上游分片或终态
            }
            case SupplierResponse.FirstValidOutput ignored -> lockFirstValidOutput(ctx);
            case SupplierResponse.TextDelta delta -> {
                lockFirstValidOutput(ctx);
                if (delta.text() != null) {
                    ctx.generatedBytes.addAndGet(delta.text().getBytes(StandardCharsets.UTF_8).length);
                    if (stream) {
                        if (!callerCancelled.get() && !execTimedOut.get()) {
                            ObjectNode d = objectMapper.createObjectNode().put("content", delta.text());
                            emitChatChunk(d, null);
                        }
                    } else {
                        ctx.contentBuf.append(delta.text());
                    }
                }
            }
            case SupplierResponse.ReasoningDelta delta -> {
                lockFirstValidOutput(ctx);
                if (delta.text() != null) {
                    ctx.generatedBytes.addAndGet(delta.text().getBytes(StandardCharsets.UTF_8).length);
                    if (stream) {
                        if (!callerCancelled.get() && !execTimedOut.get()) {
                            ObjectNode d = objectMapper.createObjectNode().put("reasoning_content", delta.text());
                            emitChatChunk(d, null);
                        }
                    } else {
                        ctx.reasoningBuf.append(delta.text());
                    }
                }
            }
            case SupplierResponse.ToolCallDelta tc -> {
                lockFirstValidOutput(ctx);
                ctx.recordToolCall(tc);
                if (tc.argumentsDelta() != null) {
                    ctx.generatedBytes.addAndGet(tc.argumentsDelta().getBytes(StandardCharsets.UTF_8).length);
                }
                if (stream && !callerCancelled.get() && !execTimedOut.get()) {
                    emitToolCallChunk(tc);
                }
            }
            case SupplierResponse.StructuredResult sr -> {
                lockFirstValidOutput(ctx);
                ctx.structuredResult = sr.payload();
            }
            case SupplierResponse.Usage usage -> ctx.usage = usage;
            case Terminal terminal -> handleTerminal(ctx, terminal);
        }
    }

    private void lockFirstValidOutput(AttemptContext ctx) {
        if (ctx.firstTokenReceived.compareAndSet(false, true)) {
            anyFirstTokenReceived.set(true);
            affinityStore.recordSuccess(affinityKey, ctx.selection.model().id(), ctx.selection.account().accountCode());
        }
    }

    private void handleTerminal(AttemptContext ctx, Terminal terminal) {
        if (terminal.validOutputProduced()) {
            ctx.firstTokenReceived.set(true);
            anyFirstTokenReceived.set(true);
        }
        if (terminal.usageOrNull() != null) {
            ctx.usage = terminal.usageOrNull();
        }
        if (terminal.status() == TerminalStatus.COMPLETED) {
            handleAttemptCompleted(ctx, terminal);
        } else if (terminal.status() == TerminalStatus.CANCELLED) {
            handleAttemptCancelled(ctx, terminal);
        } else {
            handleAttemptFailed(ctx, terminal);
        }
    }

    private void handleAttemptCompleted(AttemptContext ctx, Terminal terminal) {
        if (!ctx.finished.compareAndSet(false, true)) {
            return;
        }
        Usage effectiveUsage = ctx.usage;
        if (effectiveUsage == null) {
            long estOut = tokenEstimator.estimateBytesTokens(ctx.generatedBytes.get());
            effectiveUsage = new Usage(ctx.attemptId, ctx.selection.estInputTokens(), 0L, estOut, 0L, false);
        }
        ctx.usage = effectiveUsage;

        int httpStatus = terminal.upstreamHttpStatus() > 0 ? terminal.upstreamHttpStatus() : 200;
        completeSuccessfulAttempt(ctx, httpStatus);

        if (!callerCancelled.get() && !execTimedOut.get()) {
            if (stream) {
                String finish = terminal.finishReason() == null ? "stop" : terminal.finishReason();
                emitChatChunk(objectMapper.createObjectNode(), finish);
                if (effectiveUsage.complete()) {
                    emitUsageChunk(effectiveUsage);
                }
                forwardSseLine("[DONE]");
                completeSseEmitter();
            } else if (requestProtocol == ClientProtocol.SYSTEM_ONE && ctx.structuredResult != null) {
                deliverNonStreamSuccess(ctx.structuredResult);
            } else {
                deliverNonStreamSuccess(buildChatCompletionJson(ctx, effectiveUsage, terminal.finishReason()));
            }
        }
        String finalDisp = callerCancelled.get() ? "caller_cancelled"
                : (execTimedOut.get() ? "exec_timeout" : (queuedAllow ? "queued_allow" : "direct_allow"));
        finalizeRequest(finalDisp, execTimedOut.get() ? "exec_timeout" : null,
                callerCancelled.get() ? 499 : (execTimedOut.get() ? 504 : 200),
                null,
                (callerCancelled.get() || execTimedOut.get()) ? ctx.selection.model().supportsCancel() : null,
                !callerCancelled.get() && !execTimedOut.get());
    }

    private void handleAttemptCancelled(AttemptContext ctx, Terminal terminal) {
        if (!ctx.finished.compareAndSet(false, true)) {
            return;
        }
        boolean postFirst = ctx.firstTokenReceived.get() || terminal.validOutputProduced();
        long inTok = ctx.usage != null ? ctx.usage.inputTokens() : (postFirst ? ctx.selection.estInputTokens() : 0L);
        long outTok = ctx.usage != null ? ctx.usage.outputTokens() : tokenEstimator.estimateBytesTokens(ctx.generatedBytes.get());
        long cachedTok = ctx.usage != null ? ctx.usage.cachedInputTokens() : 0L;
        releaseRateLeaseQuietly(ctx.lease, inTok + outTok);
        boolean noCost = !postFirst && outTok == 0L;
        supplierPoolApi.releaseResource(ctx.supplierReservationId, ctx.selection.account().accountCode(), noCost);
        if (noCost && ctx.userReservationId != null) {
            userQuotaApi.releaseReservation(principal.userId(), ctx.userReservationId);
            ctx.userReservationId = null;
        }
        completedAttempts.add(new AttemptUsage(
                ctx.attemptId, ctx.attemptNo,
                ctx.selection.model().providerId(), ctx.selection.model().supplierCode(), ctx.selection.model().supplierName(),
                ctx.selection.model().supportsCancel(),
                ctx.selection.model().id(), ctx.selection.model().modelCode(),
                ctx.selection.account().accountId(), ctx.selection.account().accountCode(), ctx.selection.account().accountName(),
                ctx.selection.account().balanceScopeCode(), ctx.selection.model().billingMode().name(),
                postFirst, "CANCELLED", execTimedOut.get() ? "exec_timeout" : "caller_cancelled", null,
                inTok, cachedTok, outTok,
                ctx.userReservationId, ctx.supplierReservationId, true,
                ctx.quotaWindowStartTime, ctx.startTime, TimeFormats.now()
        ));
        String disp = execTimedOut.get() ? "exec_timeout" : "caller_cancelled";
        finalizeRequest(disp, execTimedOut.get() ? "exec_timeout" : null,
                execTimedOut.get() ? 504 : 499,
                execTimedOut.get() ? GatewayErrorCodes.EXEC_TIMEOUT : null,
                ctx.selection.model().supportsCancel(), false);
    }

    private void handleAttemptFailed(AttemptContext ctx, Terminal terminal) {
        if (!ctx.finished.compareAndSet(false, true)) {
            return;
        }
        boolean postFirstToken = ctx.firstTokenReceived.get() || anyFirstTokenReceived.get() || terminal.validOutputProduced();
        Usage usage = ctx.usage;
        boolean knownNoCostPreFirst = !postFirstToken && usage == null && isDefinitelyNoCost(terminal);
        long actualTpm = usage != null
                ? usage.inputTokens() + usage.outputTokens()
                : (postFirstToken
                        ? ctx.selection.estInputTokens() + tokenEstimator.estimateBytesTokens(ctx.generatedBytes.get())
                        : 0L);

        releaseRateLeaseQuietly(ctx.lease, actualTpm);
        supplierPoolApi.releaseResource(ctx.supplierReservationId, ctx.selection.account().accountCode(), knownNoCostPreFirst);
        if (knownNoCostPreFirst && ctx.userReservationId != null) {
            userQuotaApi.releaseReservation(principal.userId(), ctx.userReservationId);
            ctx.userReservationId = null;
        }

        String feedbackCategory = toFeedbackCategory(terminal.category());
        Long retryAfterSec = terminal.retryAfter() == null ? null : Math.max(1L, terminal.retryAfter().toSeconds());
        publishSupplierFeedbackAsync(ctx, feedbackCategory, retryAfterSec);

        if (terminal.category() == ErrorCategory.MODEL_429) {
            try {
                rateLimiterFacade.reportUpstream429(ctx.selection.model().id());
                reporter.recordUpstream429(ctx.selection.model().modelCode(), ctx.selection.model().supplierName());
            } catch (Exception ignored) {
            }
        }

        long inTok = usage != null ? usage.inputTokens() : (postFirstToken ? ctx.selection.estInputTokens() : 0L);
        long cachedTok = usage != null ? usage.cachedInputTokens() : 0L;
        long outTok = usage != null ? usage.outputTokens()
                : (postFirstToken ? tokenEstimator.estimateBytesTokens(ctx.generatedBytes.get()) : 0L);
        // 已发往上游且未拿到明确用量，同时不能确认无成本（例如首输出后断流或传输结果未知） -> PENDING_RECONCILE
        boolean feeKnown = knownNoCostPreFirst || usage != null || !terminal.sentToUpstream();

        Integer httpStatus = terminal.upstreamHttpStatus() > 0 ? terminal.upstreamHttpStatus() : null;
        completedAttempts.add(new AttemptUsage(
                ctx.attemptId, ctx.attemptNo,
                ctx.selection.model().providerId(), ctx.selection.model().supplierCode(), ctx.selection.model().supplierName(),
                ctx.selection.model().supportsCancel(),
                ctx.selection.model().id(), ctx.selection.model().modelCode(),
                ctx.selection.account().accountId(), ctx.selection.account().accountCode(), ctx.selection.account().accountName(),
                ctx.selection.account().balanceScopeCode(), ctx.selection.model().billingMode().name(),
                postFirstToken,
                postFirstToken ? "FAILED_POST_FIRST_TOKEN" : "FAILED_PRE_FIRST_TOKEN",
                feedbackCategory,
                httpStatus,
                inTok, cachedTok, outTok,
                ctx.userReservationId, ctx.supplierReservationId, feeKnown,
                ctx.quotaWindowStartTime, ctx.startTime, TimeFormats.now()
        ));

        int extHttp = toExternalHttpStatus(terminal.category());
        String extCode = toExternalErrorCode(terminal.category());
        String rejectReason = toRejectReason(terminal.category());

        // 关键硬约束：首输出之后禁止任何切换！
        if (postFirstToken || callerCancelled.get() || execTimedOut.get()) {
            terminateWithUpstreamFailure(extHttp, extCode, rejectReason);
            return;
        }

        excludedAccountCodes.add(ctx.selection.account().accountCode());
        affinityStore.invalidateAccount(affinityKey, ctx.selection.account().accountCode());
        tryFailoverOrTerminate(ctx, terminal.category(), extHttp, extCode, rejectReason,
                isFailoverEligiblePreFirst(terminal));
    }

    private void tryFailoverOrTerminate(
            AttemptContext ctx,
            ErrorCategory category,
            int extHttp,
            String extCode,
            String rejectReason,
            boolean failoverAllowed
    ) {
        if (!failoverAllowed
                || ctx.attemptNo >= maxAttempts
                || System.currentTimeMillis() >= execDeadlineMs) {
            terminateWithUpstreamFailure(extHttp, extCode, rejectReason);
            return;
        }

        RoutedSelection nextSel;
        try {
            nextSel = router.selectCandidate(
                    principal.userId(),
                    ctx.selection.groupPolicy().groupId(),
                    requestedModel,
                    affinityKey,
                    ctx.selection.estInputTokens(),
                    ctx.selection.estOutputTokens(),
                    excludedAccountCodes,
                    true,
                    requestProtocol
            );
        } catch (com.shoebill.common.web.BizException biz) {
            deliverHttpError(biz.getHttpStatus(), biz.getCode(), biz.getPublicMessage(),
                    biz.getRemainingQuotaUsd(), biz.getResetTime());
            finalizeRequest("rejected", "insufficient_quota", biz.getHttpStatus(), biz.getCode(), null, false);
            return;
        }

        if (nextSel == null) {
            terminateWithUpstreamFailure(extHttp, extCode, rejectReason);
            return;
        }

        int nextNo = ctx.attemptNo + 1;
        String nextLeaseReqId = requestId + ":a" + nextNo;
        pendingRequest.setAttemptNo(nextNo);
        pendingRequest.setActiveSelection(nextSel);
        pendingRequestRegistry.rebindLeaseRequestId(pendingRequest, pendingRequest.activeLeaseRequestId(), nextLeaseReqId);

        long remainingWaitSec = Math.max(1L, Math.min(nextSel.model().maxWaitSeconds(),
                Math.max(1L, (execDeadlineMs - System.currentTimeMillis()) / 1000L)));
        AcquireCommand cmd = new AcquireCommand(
                nextLeaseReqId,
                principal.userId(),
                nextSel.groupPolicy().groupId(),
                nextSel.model().id(),
                nextSel.estTotalTokens(),
                nextSel.groupPolicy().userConcurrencyLimit(),
                nextSel.model().totalConcurrency(),
                nextSel.groupPolicy().capacityPercent(),
                nextSel.groupPolicy().groupRpm(),
                nextSel.groupPolicy().groupTpm(),
                nextSel.groupPolicy().userQueueLimit(),
                remainingWaitSec,
                properties.instance().ingressUrl()
        );
        try {
            AcquireDecision decision = rateLimiterFacade.acquireOrEnqueueWithPublish(
                    cmd, nextSel.model().modelCode(), nextSel.groupPolicy().groupName());
            if ("DIRECT_GRANTED".equals(decision.decision())) {
                pendingRequest.setLease(decision.lease());
                admissionExecutor.execute(() -> dispatchAttempt(nextSel, decision.lease(), nextNo));
                return;
            }
            if ("ENQUEUED".equals(decision.decision())) {
                pendingRequest.setLease(decision.lease());
                pendingRequest.tryTransitionToQueuedForFailover();
                return;
            }
            excludedAccountCodes.add(nextSel.account().accountCode());
            terminateWithUpstreamFailure(extHttp, extCode, rejectReason);
        } catch (Exception ex) {
            log.warn("Failover admission error for req={}: {}", requestId, ex.getMessage());
            terminateWithUpstreamFailure(extHttp, extCode, rejectReason);
        }
    }

    private void terminateWithUpstreamFailure(int extHttp, String extCode, String rejectReason) {
        if (anyFirstTokenReceived.get() && stream) {
            sendSseErrorAndComplete(extCode, "Upstream failure after partial output.");
        } else {
            deliverHttpError(extHttp, extCode,
                    extHttp == 429 ? "Upstream rate limit exceeded." : "Upstream service error.",
                    null, null);
        }
        finalizeRequest("rejected", rejectReason, extHttp, extCode, null, false);
    }

    private void completeSuccessfulAttempt(AttemptContext ctx, int httpStatus) {
        long totalTok = ctx.usage.inputTokens() + ctx.usage.outputTokens();
        releaseRateLeaseQuietly(ctx.lease, totalTok);
        supplierPoolApi.releaseResource(ctx.supplierReservationId, ctx.selection.account().accountCode(), false);
        publishSupplierFeedbackAsync(ctx, SupplierResourceFeedbackEvent.CAT_SUCCESS, null);

        completedAttempts.add(new AttemptUsage(
                ctx.attemptId, ctx.attemptNo,
                ctx.selection.model().providerId(), ctx.selection.model().supplierCode(), ctx.selection.model().supplierName(),
                ctx.selection.model().supportsCancel(),
                ctx.selection.model().id(), ctx.selection.model().modelCode(),
                ctx.selection.account().accountId(), ctx.selection.account().accountCode(), ctx.selection.account().accountName(),
                ctx.selection.account().balanceScopeCode(), ctx.selection.model().billingMode().name(),
                ctx.firstTokenReceived.get(),
                "SUCCEEDED",
                null,
                httpStatus,
                ctx.usage.inputTokens(),
                ctx.usage.cachedInputTokens(),
                ctx.usage.outputTokens(),
                ctx.userReservationId,
                ctx.supplierReservationId,
                true,
                ctx.quotaWindowStartTime,
                ctx.startTime,
                TimeFormats.now()
        ));
    }

    private void cleanupBeforeSend(AttemptContext ctx) {
        ctx.finished.set(true);
        releaseRateLeaseQuietly(ctx.lease, 0L);
    }

    private void recordAbortedAttempt(
            AttemptContext ctx,
            String status,
            String failReason,
            Integer httpStatus,
            Long inTok,
            Long outTok,
            boolean feeKnown
    ) {
        completedAttempts.add(new AttemptUsage(
                ctx.attemptId, ctx.attemptNo,
                ctx.selection.model().providerId(), ctx.selection.model().supplierCode(), ctx.selection.model().supplierName(),
                ctx.selection.model().supportsCancel(),
                ctx.selection.model().id(), ctx.selection.model().modelCode(),
                ctx.selection.account().accountId(), ctx.selection.account().accountCode(), ctx.selection.account().accountName(),
                ctx.selection.account().balanceScopeCode(), ctx.selection.model().billingMode().name(),
                false, status, failReason, httpStatus,
                inTok == null ? 0L : inTok, 0L, outTok == null ? 0L : outTok,
                ctx.userReservationId, ctx.supplierReservationId, feeKnown,
                ctx.quotaWindowStartTime, ctx.startTime, TimeFormats.now()
        ));
    }

    public void onCallerDisconnected() {
        if (!callerCancelled.compareAndSet(false, true)) {
            return;
        }
        AttemptContext ctx = this.activeAttempt;
        if (ctx == null || ctx.finished.get()) {
            return;
        }
        if (ctx.selection.model().supportsCancel()) {
            abortActiveAttempt(ctx, "CANCELLED", "caller_cancelled");
            finalizeRequest("caller_cancelled", null, 499, null, true, false);
        } else {
            scheduleHardCap(ctx);
        }
    }

    private void finishAsExecTimeout() {
        deliverHttpError(504, GatewayErrorCodes.EXEC_TIMEOUT,
                "Upstream execution timeout exceeded.", null, null);
        finalizeRequest("exec_timeout", "exec_timeout", 504, GatewayErrorCodes.EXEC_TIMEOUT, null, false);
    }

    private void onExecTimeout() {
        if (!execTimedOut.compareAndSet(false, true) || finalized.get()) {
            return;
        }
        AttemptContext ctx = this.activeAttempt;
        if (!anyFirstTokenReceived.get()) {
            deliverHttpError(504, GatewayErrorCodes.EXEC_TIMEOUT,
                    "Upstream execution timeout exceeded.", null, null);
        } else if (stream) {
            sendSseErrorAndComplete(GatewayErrorCodes.EXEC_TIMEOUT, "Upstream execution timeout exceeded.");
        }
        if (ctx != null && !ctx.finished.get()) {
            if (ctx.selection.model().supportsCancel()) {
                abortActiveAttempt(ctx, "CANCELLED", "exec_timeout");
                finalizeRequest("exec_timeout", "exec_timeout", 504, GatewayErrorCodes.EXEC_TIMEOUT, true, false);
            } else {
                scheduleHardCap(ctx);
            }
        }
    }

    public void abortOnShutdown(boolean force) {
        AttemptContext ctx = this.activeAttempt;
        if (ctx == null || ctx.finished.get()) return;
        if (force || ctx.selection.model().supportsCancel()) {
            abortActiveAttempt(ctx, "CANCELLED", "shutdown_abort");
            finalizeRequest("caller_cancelled", null, 503, GatewayErrorCodes.DEPENDENCY_UNAVAILABLE, true, false);
        }
    }

    private void scheduleHardCap(AttemptContext ctx) {
        if (this.hardCapFuture != null) return;
        long capSec = Math.max(1L, settingsApi.current().nonCancellableHardCapSeconds());
        this.hardCapFuture = heartbeatScheduler.schedule(() -> {
            if (!ctx.finished.get()) {
                abortActiveAttempt(ctx, "CANCELLED", "non_cancellable_hard_cap");
                String disp = execTimedOut.get() ? "exec_timeout" : "caller_cancelled";
                finalizeRequest(disp, execTimedOut.get() ? "exec_timeout" : null,
                        execTimedOut.get() ? 504 : 499,
                        execTimedOut.get() ? GatewayErrorCodes.EXEC_TIMEOUT : null,
                        false, false);
            }
        }, capSec, TimeUnit.SECONDS);
    }

    private void abortActiveAttempt(AttemptContext ctx, String status, String reason) {
        if (!ctx.finished.compareAndSet(false, true)) {
            return;
        }
        if (ctx.invocation != null) {
            ctx.invocation.cancel();
        }
        long outEst = tokenEstimator.estimateBytesTokens(ctx.generatedBytes.get());
        long inTok = ctx.usage != null ? ctx.usage.inputTokens()
                : (ctx.firstTokenReceived.get() ? ctx.selection.estInputTokens() : 0L);
        long outTok = ctx.usage != null ? ctx.usage.outputTokens() : outEst;
        releaseRateLeaseQuietly(ctx.lease, inTok + outTok);
        boolean noCost = !ctx.firstTokenReceived.get() && outTok == 0L;
        supplierPoolApi.releaseResource(ctx.supplierReservationId, ctx.selection.account().accountCode(), noCost);
        if (noCost && ctx.userReservationId != null) {
            userQuotaApi.releaseReservation(principal.userId(), ctx.userReservationId);
            ctx.userReservationId = null;
        }
        completedAttempts.add(new AttemptUsage(
                ctx.attemptId, ctx.attemptNo,
                ctx.selection.model().providerId(), ctx.selection.model().supplierCode(), ctx.selection.model().supplierName(),
                ctx.selection.model().supportsCancel(),
                ctx.selection.model().id(), ctx.selection.model().modelCode(),
                ctx.selection.account().accountId(), ctx.selection.account().accountCode(), ctx.selection.account().accountName(),
                ctx.selection.account().balanceScopeCode(), ctx.selection.model().billingMode().name(),
                ctx.firstTokenReceived.get(), status, reason, null,
                inTok, 0L, outTok,
                ctx.userReservationId, ctx.supplierReservationId, true,
                ctx.quotaWindowStartTime, ctx.startTime, TimeFormats.now()
        ));
    }

    private void finalizeRequest(
            String disposition,
            String rejectReason,
            int httpStatus,
            String errorCode,
            Boolean upstreamStopped,
            boolean success
    ) {
        if (!finalized.compareAndSet(false, true)) {
            return;
        }
        if (execTimeoutFuture != null) execTimeoutFuture.cancel(false);
        if (hardCapFuture != null) hardCapFuture.cancel(false);
        reporter.unregisterActiveSlot(requestId);
        pendingRequestRegistry.markFinished(pendingRequest);

        long nowMs = System.currentTimeMillis();
        long execMs = Math.max(0L, nowMs - (createTimeMs + queueWaitMs));
        List<AttemptUsage> snapshotAttempts;
        synchronized (completedAttempts) {
            snapshotAttempts = new ArrayList<>(completedAttempts);
        }
        finalizationService.finalizeAndPublish(new FinalizationPayload(
                requestId,
                requestedModel,
                pendingRequest.initialSelection().schedulingScope(),
                principal.userId(),
                principal.userCode(),
                principal.username(),
                principal.apiKeyId(),
                principal.apiKeyCode(),
                principal.keyPrefix(),
                pendingRequest.initialSelection().groupPolicy().groupId(),
                pendingRequest.initialSelection().groupPolicy().groupCode(),
                pendingRequest.initialSelection().groupPolicy().groupName(),
                reasoningEffort,
                disposition,
                rejectReason,
                triggerCondition,
                httpStatus,
                errorCode,
                queueWaitMs,
                execMs,
                upstreamStopped,
                success,
                properties.instance().id(),
                createTime,
                TimeFormats.now(),
                snapshotAttempts
        ));
    }

    private void publishSupplierFeedbackAsync(AttemptContext ctx, String feedbackCategory, Long retryAfterSec) {
        if ("CLIENT_PARAM_ERROR".equals(feedbackCategory) || "PRE_SEND_UNAVAILABLE".equals(feedbackCategory)) {
            return;
        }
        try {
            finalizationService.publishResourceFeedback(new SupplierResourceFeedbackEvent(
                    CodeGenerator.newCode("fbk"),
                    requestId,
                    ctx.attemptId,
                    ctx.selection.model().providerId(),
                    ctx.selection.model().supplierCode(),
                    ctx.selection.model().id(),
                    ctx.selection.model().modelCode(),
                    ctx.selection.account().accountId(),
                    ctx.selection.account().accountCode(),
                    ctx.selection.account().balanceScopeCode(),
                    feedbackCategory,
                    ctx.selection.schedulingScope(),
                    ctx.firstTokenReceived.get(),
                    retryAfterSec,
                    TimeFormats.now()
            ));
        } catch (Exception ex) {
            log.debug("Async feedback publish failed for req={}: {}", requestId, ex.getMessage());
        }
    }

    private void emitChatChunk(ObjectNode delta, String finishReason) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("id", "chatcmpl-" + requestId);
        root.put("object", "chat.completion.chunk");
        root.put("created", createdEpochSec);
        root.put("model", requestedModel);
        ArrayNode choices = root.putArray("choices");
        ObjectNode choice = choices.addObject();
        choice.put("index", 0);
        choice.set("delta", delta);
        if (finishReason == null) {
            choice.putNull("finish_reason");
        } else {
            choice.put("finish_reason", finishReason);
        }
        forwardSseJson(root);
    }

    private void emitToolCallChunk(SupplierResponse.ToolCallDelta tc) {
        ObjectNode delta = objectMapper.createObjectNode();
        ArrayNode toolCalls = delta.putArray("tool_calls");
        ObjectNode item = toolCalls.addObject();
        item.put("index", tc.index());
        if (tc.id() != null) {
            item.put("id", tc.id());
            item.put("type", "function");
        }
        ObjectNode fn = item.putObject("function");
        if (tc.name() != null) {
            fn.put("name", tc.name());
        }
        fn.put("arguments", tc.argumentsDelta() == null ? "" : tc.argumentsDelta());
        emitChatChunk(delta, null);
    }

    private void emitUsageChunk(Usage usage) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("id", "chatcmpl-" + requestId);
        root.put("object", "chat.completion.chunk");
        root.put("created", createdEpochSec);
        root.put("model", requestedModel);
        root.putArray("choices");
        root.set("usage", buildUsageNode(usage));
        forwardSseJson(root);
    }

    private ObjectNode buildChatCompletionJson(AttemptContext ctx, Usage usage, String finishReason) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("id", "chatcmpl-" + requestId);
        root.put("object", "chat.completion");
        root.put("created", createdEpochSec);
        root.put("model", requestedModel);
        ArrayNode choices = root.putArray("choices");
        ObjectNode choice = choices.addObject();
        choice.put("index", 0);
        ObjectNode message = choice.putObject("message");
        message.put("role", "assistant");
        if (ctx.contentBuf.length() > 0) {
            message.put("content", ctx.contentBuf.toString());
        } else if (ctx.toolCalls.isEmpty()) {
            message.put("content", "");
        } else {
            message.putNull("content");
        }
        if (ctx.reasoningBuf.length() > 0) {
            message.put("reasoning_content", ctx.reasoningBuf.toString());
        }
        if (!ctx.toolCalls.isEmpty()) {
            ArrayNode tcArr = message.putArray("tool_calls");
            for (ToolCallAccumulator acc : ctx.toolCalls.values()) {
                ObjectNode tc = tcArr.addObject();
                if (acc.id != null) tc.put("id", acc.id);
                tc.put("type", "function");
                ObjectNode fn = tc.putObject("function");
                fn.put("name", acc.name == null ? "" : acc.name);
                fn.put("arguments", acc.args.toString());
            }
        }
        choice.put("finish_reason", finishReason == null ? "stop" : finishReason);
        root.set("usage", buildUsageNode(usage));
        return root;
    }

    private ObjectNode buildUsageNode(Usage usage) {
        ObjectNode u = objectMapper.createObjectNode();
        u.put("prompt_tokens", usage.inputTokens());
        u.put("completion_tokens", usage.outputTokens());
        u.put("total_tokens", usage.inputTokens() + usage.outputTokens());
        if (usage.cachedInputTokens() > 0L) {
            u.putObject("prompt_tokens_details").put("cached_tokens", usage.cachedInputTokens());
        }
        if (usage.reasoningTokens() > 0L) {
            u.putObject("completion_tokens_details").put("reasoning_tokens", usage.reasoningTokens());
        }
        return u;
    }

    private static boolean isDefinitelyNoCost(Terminal t) {
        if (!t.sentToUpstream()) {
            return true;
        }
        return switch (t.category()) {
            case AUTH_FAILED, ACCOUNT_429, MODEL_429, INSUFFICIENT_BALANCE,
                 QUOTA_EXHAUSTED, CREDENTIAL_UNAVAILABLE, CLIENT_PARAM_ERROR -> true;
            default -> false;
        };
    }

    private static boolean isFailoverEligiblePreFirst(Terminal t) {
        return switch (t.category()) {
            case AUTH_FAILED, ACCOUNT_429, INSUFFICIENT_BALANCE,
                 QUOTA_EXHAUSTED, CREDENTIAL_UNAVAILABLE, TRANSPORT_ERROR -> true;
            case UPSTREAM_5XX -> t.upstreamHttpStatus() == 0
                    || t.upstreamHttpStatus() == 502
                    || t.upstreamHttpStatus() == 503
                    || t.upstreamHttpStatus() == 504;
            default -> false;
        };
    }

    private static String toFeedbackCategory(ErrorCategory cat) {
        return switch (cat) {
            case AUTH_FAILED -> SupplierResourceFeedbackEvent.CAT_AUTH_FAILED;
            case ACCOUNT_429 -> SupplierResourceFeedbackEvent.CAT_ACCOUNT_429;
            case MODEL_429 -> SupplierResourceFeedbackEvent.CAT_MODEL_OR_UNKNOWN_429;
            case INSUFFICIENT_BALANCE -> SupplierResourceFeedbackEvent.CAT_INSUFFICIENT_BALANCE;
            case QUOTA_EXHAUSTED -> SupplierResourceFeedbackEvent.CAT_QUOTA_EXHAUSTED;
            case UPSTREAM_5XX, TRANSPORT_ERROR -> SupplierResourceFeedbackEvent.CAT_CONNECT_OR_STREAM_ABORT;
            case CLIENT_PARAM_ERROR -> "CLIENT_PARAM_ERROR";
            case CREDENTIAL_UNAVAILABLE -> "PRE_SEND_UNAVAILABLE";
            default -> SupplierResourceFeedbackEvent.CAT_MODEL_OR_UNKNOWN_429;
        };
    }

    private static int toExternalHttpStatus(ErrorCategory cat) {
        return switch (cat) {
            case ACCOUNT_429, MODEL_429, QUOTA_EXHAUSTED, INSUFFICIENT_BALANCE -> 429;
            case CREDENTIAL_UNAVAILABLE -> 503;
            case TIMEOUT -> 504;
            default -> 502;
        };
    }

    private static String toExternalErrorCode(ErrorCategory cat) {
        return switch (cat) {
            case ACCOUNT_429, MODEL_429, QUOTA_EXHAUSTED, INSUFFICIENT_BALANCE -> GatewayErrorCodes.UPSTREAM_429;
            case CREDENTIAL_UNAVAILABLE -> GatewayErrorCodes.NO_AVAILABLE_UPSTREAM;
            case TIMEOUT -> GatewayErrorCodes.EXEC_TIMEOUT;
            default -> GatewayErrorCodes.UPSTREAM_ERROR;
        };
    }

    private static String toRejectReason(ErrorCategory cat) {
        return switch (cat) {
            case ACCOUNT_429, MODEL_429, QUOTA_EXHAUSTED, INSUFFICIENT_BALANCE -> "upstream_429";
            case TIMEOUT -> "exec_timeout";
            default -> "upstream_error";
        };
    }

    private void releaseRateLeaseQuietly(LeaseHandle lease, long actualTokens) {
        if (lease == null) return;
        try {
            rateLimiterFacade.unregisterFormalLease(lease.requestId());
        } catch (Exception ignored) {
        }
        try {
            rateLimiterFacade.releaseAndSettle(lease, Math.max(0L, actualTokens));
        } catch (Exception ex) {
            log.warn("Failed releasing lease req={}: {}", lease.requestId(), ex.getMessage());
        }
    }

    private void forwardSseJson(JsonNode node) {
        try {
            forwardSseLine(objectMapper.writeValueAsString(node));
        } catch (Exception ignored) {
        }
    }

    private void forwardSseLine(String data) {
        if (sseEmitter == null) return;
        streamWriterExecutor.execute(() -> {
            try {
                sseEmitter.send(SseEmitter.event().data(data, MediaType.TEXT_PLAIN));
            } catch (Exception ex) {
                onCallerDisconnected();
            }
        });
    }

    private void completeSseEmitter() {
        if (sseEmitter != null && clientDelivered.compareAndSet(false, true)) {
            streamWriterExecutor.execute(() -> {
                try {
                    sseEmitter.complete();
                } catch (Exception ignored) {
                }
            });
        }
    }

    private void sendSseErrorAndComplete(String errorCode, String message) {
        if (sseEmitter != null && clientDelivered.compareAndSet(false, true)) {
            streamWriterExecutor.execute(() -> {
                try {
                    String json = objectMapper.writeValueAsString(ApiErrorResponse.of(errorCode, message));
                    sseEmitter.send(SseEmitter.event().data(json, MediaType.APPLICATION_JSON));
                    sseEmitter.send(SseEmitter.event().data("[DONE]", MediaType.TEXT_PLAIN));
                    sseEmitter.complete();
                } catch (Exception ignored) {
                }
            });
        }
    }

    private void deliverNonStreamSuccess(JsonNode body) {
        if (deferredResult != null && clientDelivered.compareAndSet(false, true)) {
            deferredResult.setResult(ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(body));
        }
    }

    private void deliverHttpError(
            int httpStatus,
            String code,
            String message,
            BigDecimal remainingQuotaUsd,
            String resetTime
    ) {
        if (!clientDelivered.compareAndSet(false, true)) {
            return;
        }
        ApiErrorResponse body = (remainingQuotaUsd != null)
                ? ApiErrorResponse.insufficientQuota(code, message, remainingQuotaUsd, resetTime)
                : ApiErrorResponse.of(code, message);
        if (deferredResult != null) {
            deferredResult.setResult(ResponseEntity.status(httpStatus).contentType(MediaType.APPLICATION_JSON).body(body));
            return;
        }
        if (sseEmitter != null) {
            streamWriterExecutor.execute(() -> {
                try {
                    String json = objectMapper.writeValueAsString(body);
                    sseEmitter.send(SseEmitter.event().data(json, MediaType.APPLICATION_JSON));
                    sseEmitter.send(SseEmitter.event().data("[DONE]", MediaType.TEXT_PLAIN));
                    sseEmitter.complete();
                } catch (Exception ignored) {
                }
            });
        }
    }

    private static final class ToolCallAccumulator {
        String id;
        String name;
        final StringBuilder args = new StringBuilder();
    }

    private static final class AttemptContext {
        final String attemptId;
        final int attemptNo;
        final RoutedSelection selection;
        final LeaseHandle lease;
        final LocalDateTime startTime;
        final AtomicBoolean firstTokenReceived = new AtomicBoolean(false);
        final AtomicBoolean finished = new AtomicBoolean(false);
        final AtomicLong generatedBytes = new AtomicLong(0L);
        final StringBuilder contentBuf = new StringBuilder();
        final StringBuilder reasoningBuf = new StringBuilder();
        final TreeMap<Integer, ToolCallAccumulator> toolCalls = new TreeMap<>();
        volatile JsonNode structuredResult;
        volatile String userReservationId;
        volatile String supplierReservationId;
        volatile LocalDateTime quotaWindowStartTime;
        volatile AcquiredResourceHandle acquiredHandle;
        volatile SupplierInvocation invocation;
        volatile Usage usage;

        AttemptContext(String attemptId, int attemptNo, RoutedSelection selection, LeaseHandle lease, LocalDateTime startTime) {
            this.attemptId = attemptId;
            this.attemptNo = attemptNo;
            this.selection = selection;
            this.lease = lease;
            this.startTime = startTime;
        }

        void recordToolCall(SupplierResponse.ToolCallDelta tc) {
            ToolCallAccumulator acc = toolCalls.computeIfAbsent(tc.index(), i -> new ToolCallAccumulator());
            if (tc.id() != null && !tc.id().isBlank()) acc.id = tc.id();
            if (tc.name() != null && !tc.name().isBlank()) acc.name = tc.name();
            if (tc.argumentsDelta() != null && !tc.argumentsDelta().isEmpty()) acc.args.append(tc.argumentsDelta());
        }
    }
}
