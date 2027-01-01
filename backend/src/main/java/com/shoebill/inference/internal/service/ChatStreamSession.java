package com.shoebill.inference.internal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.common.util.CodeGenerator;
import com.shoebill.common.util.TimeFormats;
import com.shoebill.common.web.ApiErrorResponse;
import com.shoebill.consumption.TokenUsageRecorded.AttemptUsage;
import com.shoebill.consumption.UserQuotaApi;
import com.shoebill.consumption.UserQuotaReserveResult;
import com.shoebill.identity.AuthenticatedPrincipal;
import com.shoebill.inference.internal.service.InferenceFinalizationService.FinalizationPayload;
import com.shoebill.inference.internal.service.InferenceRouter.RoutedSelection;
import com.shoebill.inference.internal.service.SseLineSubscriber.StreamEventSink;
import com.shoebill.inference.internal.service.TokenUsageParser.ParsedUsage;
import com.shoebill.inference.internal.service.UpstreamErrorClassifier.ErrorClassification;
import com.shoebill.ratelimiter.AcquireCommand;
import com.shoebill.ratelimiter.AcquireDecision;
import com.shoebill.ratelimiter.LeaseHandle;
import com.shoebill.ratelimiter.RateLimiterFacade;
import com.shoebill.reporter.ActiveSlotSnapshot;
import com.shoebill.reporter.ShoebillReporter;
import com.shoebill.settings.SettingsApi;
import com.shoebill.supplier.AcquiredResourceHandle;
import com.shoebill.supplier.SupplierPoolApi;
import com.shoebill.supplier.SupplierResourceFeedbackEvent;
import java.math.BigDecimal;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 单个推理请求的上游执行与有限 Failover 会话：
 * - 首 Token 前：符合条件的源级故障立即排除来源，释放旧租约/无费用预留，并在原范围/总时限/最大尝试次数内 Failover；
 * - 首 Token 后：严格禁止任何切换，按流式错误事件或非流失败收尾，保留已产生用量；
 * - 终态：原子保存请求与尝试明细并发布持久化 TokenUsageRecorded 事件。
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
    private final boolean queuedAllow;
    private final long queueWaitMs;
    private final String triggerCondition;
    private final PendingRequest pendingRequest;

    private final RateLimiterFacade rateLimiterFacade;
    private final PendingRequestRegistry pendingRequestRegistry;
    private final SupplierPoolApi supplierPoolApi;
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
        this.requestId = requestId;
        this.principal = principal;
        this.requestedModel = requestedModel;
        this.affinityKey = affinityKey;
        this.reasoningEffort = reasoningEffort;
        this.requestBody = requestBody;
        this.rawRequestJson = rawRequestJson;
        this.stream = stream;
        this.queuedAllow = queuedAllow;
        this.queueWaitMs = queueWaitMs;
        this.triggerCondition = triggerCondition;
        this.pendingRequest = pendingRequest;
        this.rateLimiterFacade = rateLimiterFacade;
        this.pendingRequestRegistry = pendingRequestRegistry;
        this.supplierPoolApi = supplierPoolApi;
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

        // 2. 复核共享健康状态并原子预留供应商资源（含 API_KEY 余额预留）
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
            tryFailoverOrTerminate(ctx, new ErrorClassification(
                    true, "PRE_SEND_UNAVAILABLE", false,
                    503, GatewayErrorCodes.NO_AVAILABLE_UPSTREAM, "upstream_error", null
            ));
            return;
        }
        ctx.supplierReservationId = resHandle.reservationId();
        ctx.acquiredHandle = resHandle;

        // 3. 发起上游请求（流式或非流式）
        if (stream) {
            dispatchStream(ctx);
        } else {
            dispatchNonStream(ctx);
        }
    }

    private void dispatchStream(AttemptContext ctx) {
        SseLineSubscriber subscriber = new SseLineSubscriber(new StreamEventSink() {
            @Override
            public void onUpstreamHttpError(int statusCode, HttpHeaders headers, String errorBody) {
                ErrorClassification cls = UpstreamErrorClassifier.classifyHttp(statusCode, headers, errorBody);
                handleAttemptFailure(ctx, statusCode, cls, null);
            }

            @Override
            public void onUpstreamSseData(String payload) {
                handleStreamSseData(ctx, payload);
            }

            @Override
            public void onUpstreamStreamError(Throwable error) {
                ErrorClassification cls = UpstreamErrorClassifier.classifyTransportFailure(error);
                handleAttemptFailure(ctx, null, cls, error);
            }

            @Override
            public void onUpstreamStreamComplete() {
                handleStreamComplete(ctx);
            }
        });
        ctx.subscriber = subscriber;

        CompletableFuture<HttpResponse<Void>> fut = supplierPoolApi.sendStream(
                ctx.selection.model().id(),
                ctx.selection.account().accountCode(),
                rawRequestJson,
                respInfo -> {
                    subscriber.onUpstreamHeaders(respInfo.statusCode(), respInfo.headers());
                    return HttpResponse.BodySubscribers.fromLineSubscriber(subscriber);
                }
        );
        ctx.inFlightFuture = fut;
        fut.whenComplete((resp, err) -> {
            if (err != null && !ctx.finished.get()) {
                ErrorClassification cls = UpstreamErrorClassifier.classifyTransportFailure(err);
                handleAttemptFailure(ctx, null, cls, err);
            }
        });
    }

    private void dispatchNonStream(AttemptContext ctx) {
        CompletableFuture<HttpResponse<String>> fut = supplierPoolApi.sendNonStream(
                ctx.selection.model().id(),
                ctx.selection.account().accountCode(),
                rawRequestJson
        );
        ctx.inFlightFuture = fut;
        fut.whenComplete((resp, err) -> {
            if (ctx.finished.get()) {
                return;
            }
            if (err != null) {
                ErrorClassification cls = UpstreamErrorClassifier.classifyTransportFailure(err);
                handleAttemptFailure(ctx, null, cls, err);
                return;
            }
            int code = resp.statusCode();
            if (code >= 400) {
                ErrorClassification cls = UpstreamErrorClassifier.classifyHttp(code, resp.headers(), resp.body());
                handleAttemptFailure(ctx, code, cls, null);
                return;
            }
            try {
                JsonNode root = objectMapper.readTree(resp.body());
                if (FirstTokenDetector.isFirstValidTokenChunk(root)) {
                    ctx.firstTokenReceived.set(true);
                    anyFirstTokenReceived.set(true);
                    affinityStore.recordSuccess(affinityKey, ctx.selection.model().id(), ctx.selection.account().accountCode());
                }
                JsonNode usageNode = root.get("usage");
                ParsedUsage parsed = TokenUsageParser.parseUsage(usageNode, ctx.selection.estInputTokens());
                if (usageNode == null || usageNode.isNull()) {
                    long outEst = tokenEstimator.estimateBytesTokens(
                            resp.body() == null ? 0L : resp.body().getBytes(StandardCharsets.UTF_8).length);
                    parsed = new ParsedUsage(ctx.selection.estInputTokens(), 0L, outEst,
                            ctx.selection.estInputTokens() + outEst);
                }
                ctx.parsedUsage = parsed;
                if (!ctx.finished.compareAndSet(false, true)) {
                    return;
                }
                completeSuccessfulAttempt(ctx, code);
                if (!callerCancelled.get() && !execTimedOut.get()) {
                    deliverNonStreamSuccess(root);
                }
                String finalDisp = callerCancelled.get() ? "caller_cancelled"
                        : (execTimedOut.get() ? "exec_timeout" : (queuedAllow ? "queued_allow" : "direct_allow"));
                finalizeRequest(finalDisp, execTimedOut.get() ? "exec_timeout" : null,
                        callerCancelled.get() ? 499 : (execTimedOut.get() ? 504 : 200),
                        null, callerCancelled.get() || execTimedOut.get() ? Boolean.FALSE : null,
                        !callerCancelled.get() && !execTimedOut.get());
            } catch (Exception parseEx) {
                ErrorClassification cls = UpstreamErrorClassifier.classifyTransportFailure(parseEx);
                handleAttemptFailure(ctx, code, cls, parseEx);
            }
        });
    }

    private void handleStreamSseData(AttemptContext ctx, String payload) {
        if (payload == null) {
            return;
        }
        String trimmed = payload.trim();
        if (trimmed.isEmpty() || "[DONE]".equals(trimmed)) {
            if ("[DONE]".equals(trimmed) && !callerCancelled.get() && !execTimedOut.get()) {
                forwardSseLine("[DONE]");
            }
            return;
        }
        try {
            JsonNode node = objectMapper.readTree(trimmed);
            if (!ctx.firstTokenReceived.get() && FirstTokenDetector.isFirstValidTokenChunk(node)) {
                if (ctx.firstTokenReceived.compareAndSet(false, true)) {
                    anyFirstTokenReceived.set(true);
                    affinityStore.recordSuccess(affinityKey, ctx.selection.model().id(), ctx.selection.account().accountCode());
                }
            }
            JsonNode usageNode = node.get("usage");
            if (usageNode != null && !usageNode.isNull() && usageNode.isObject()) {
                ctx.parsedUsage = TokenUsageParser.parseUsage(usageNode, ctx.selection.estInputTokens());
            }
            ctx.generatedBytes.addAndGet(trimmed.getBytes(StandardCharsets.UTF_8).length);
        } catch (Exception ignored) {
        }

        if (!callerCancelled.get() && !execTimedOut.get()) {
            forwardSseLine(trimmed);
        }
    }

    private void handleStreamComplete(AttemptContext ctx) {
        if (!ctx.finished.compareAndSet(false, true)) {
            return;
        }
        if (ctx.parsedUsage == null) {
            long estOut = tokenEstimator.estimateBytesTokens(ctx.generatedBytes.get());
            ctx.parsedUsage = new ParsedUsage(ctx.selection.estInputTokens(), 0L, estOut,
                    ctx.selection.estInputTokens() + estOut);
        }
        completeSuccessfulAttempt(ctx, 200);
        if (!callerCancelled.get() && !execTimedOut.get()) {
            completeSseEmitter();
        }
        String finalDisp = callerCancelled.get() ? "caller_cancelled"
                : (execTimedOut.get() ? "exec_timeout" : (queuedAllow ? "queued_allow" : "direct_allow"));
        finalizeRequest(finalDisp, execTimedOut.get() ? "exec_timeout" : null,
                callerCancelled.get() ? 499 : (execTimedOut.get() ? 504 : 200),
                null,
                (callerCancelled.get() || execTimedOut.get()) ? ctx.selection.model().supportsCancel() : null,
                !callerCancelled.get() && !execTimedOut.get());
    }

    private void handleAttemptFailure(
            AttemptContext ctx,
            Integer httpStatus,
            ErrorClassification cls,
            Throwable err
    ) {
        if (!ctx.finished.compareAndSet(false, true)) {
            return;
        }
        boolean postFirstToken = ctx.firstTokenReceived.get() || anyFirstTokenReceived.get();
        long actualTpm = ctx.parsedUsage != null
                ? ctx.parsedUsage.promptTokens() + ctx.parsedUsage.completionTokens()
                : (postFirstToken
                        ? ctx.selection.estInputTokens() + tokenEstimator.estimateBytesTokens(ctx.generatedBytes.get())
                        : 0L);

        releaseRateLeaseQuietly(ctx.lease, actualTpm);
        boolean confirmNoCost = !postFirstToken && actualTpm == 0L;
        supplierPoolApi.releaseResource(ctx.supplierReservationId, ctx.selection.account().accountCode(), confirmNoCost);
        if (confirmNoCost && ctx.userReservationId != null) {
            userQuotaApi.releaseReservation(principal.userId(), ctx.userReservationId);
            ctx.userReservationId = null;
        }

        // 异步反馈供应商健康/冷却状态
        publishSupplierFeedbackAsync(ctx, cls);
        if (cls.triggerModel429Downscale()) {
            try {
                rateLimiterFacade.reportUpstream429(ctx.selection.model().id());
                reporter.recordUpstream429(ctx.selection.model().modelCode(), ctx.selection.model().supplierName());
            } catch (Exception ignored) {
            }
        }

        long inTok = ctx.parsedUsage != null ? ctx.parsedUsage.promptTokens() : (postFirstToken ? ctx.selection.estInputTokens() : 0L);
        long cachedTok = ctx.parsedUsage != null ? ctx.parsedUsage.cachedInputTokens() : 0L;
        long outTok = ctx.parsedUsage != null ? ctx.parsedUsage.completionTokens()
                : (postFirstToken ? tokenEstimator.estimateBytesTokens(ctx.generatedBytes.get()) : 0L);
        boolean feeKnown = confirmNoCost || ctx.parsedUsage != null || postFirstToken;

        completedAttempts.add(new AttemptUsage(
                ctx.attemptId, ctx.attemptNo,
                ctx.selection.model().providerId(), ctx.selection.model().supplierCode(), ctx.selection.model().supplierName(),
                ctx.selection.model().supportsCancel(),
                ctx.selection.model().id(), ctx.selection.model().modelCode(),
                ctx.selection.account().accountId(), ctx.selection.account().accountCode(), ctx.selection.account().accountName(),
                ctx.selection.account().balanceScopeCode(), ctx.selection.model().supplierType().name(),
                postFirstToken,
                postFirstToken ? "FAILED_POST_FIRST_TOKEN" : "FAILED_PRE_FIRST_TOKEN",
                cls.feedbackCategory(),
                httpStatus,
                inTok, cachedTok, outTok,
                ctx.userReservationId, ctx.supplierReservationId, feeKnown,
                ctx.quotaWindowStartTime, ctx.startTime, TimeFormats.now()
        ));

        // 关键硬约束：首 Token 之后禁止切换！
        if (postFirstToken || callerCancelled.get() || execTimedOut.get()) {
            terminateWithUpstreamFailure(cls);
            return;
        }

        excludedAccountCodes.add(ctx.selection.account().accountCode());
        affinityStore.invalidateAccount(affinityKey, ctx.selection.account().accountCode());
        tryFailoverOrTerminate(ctx, cls);
    }

    private void tryFailoverOrTerminate(AttemptContext ctx, ErrorClassification lastCls) {
        if (!lastCls.failoverAllowedPreFirstToken()
                || ctx.attemptNo >= maxAttempts
                || System.currentTimeMillis() >= execDeadlineMs) {
            terminateWithUpstreamFailure(lastCls);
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
                    true
            );
        } catch (com.shoebill.common.web.BizException biz) {
            deliverHttpError(biz.getHttpStatus(), biz.getCode(), biz.getPublicMessage(),
                    biz.getRemainingQuotaUsd(), biz.getResetTime());
            finalizeRequest("rejected", "insufficient_quota", biz.getHttpStatus(), biz.getCode(), null, false);
            return;
        }

        if (nextSel == null) {
            terminateWithUpstreamFailure(lastCls);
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
            // 新候选限流拒绝：继续排除或结束
            excludedAccountCodes.add(nextSel.account().accountCode());
            terminateWithUpstreamFailure(lastCls);
        } catch (Exception ex) {
            log.warn("Failover admission error for req={}: {}", requestId, ex.getMessage());
            terminateWithUpstreamFailure(lastCls);
        }
    }

    private void terminateWithUpstreamFailure(ErrorClassification cls) {
        if (anyFirstTokenReceived.get() && stream) {
            // 流已开始或首 Token 已生成：发送流式错误事件并结束流，不改 HTTP 状态码
            sendSseErrorAndComplete(cls.externalErrorCode(), "Upstream failure after partial output.");
        } else {
            deliverHttpError(cls.externalHttpStatus(), cls.externalErrorCode(),
                    cls.externalHttpStatus() == 429 ? "Upstream rate limit exceeded." : "Upstream service error.",
                    null, null);
        }
        finalizeRequest("rejected", cls.rejectReason(),
                cls.externalHttpStatus(), cls.externalErrorCode(), null, false);
    }

    private void completeSuccessfulAttempt(AttemptContext ctx, int httpStatus) {
        long totalTok = ctx.parsedUsage.promptTokens() + ctx.parsedUsage.completionTokens();
        releaseRateLeaseQuietly(ctx.lease, totalTok);
        supplierPoolApi.releaseResource(ctx.supplierReservationId, ctx.selection.account().accountCode(), false);
        publishSupplierFeedbackAsync(ctx, new ErrorClassification(
                false, SupplierResourceFeedbackEvent.CAT_SUCCESS, false, 200, null, null, null));

        completedAttempts.add(new AttemptUsage(
                ctx.attemptId, ctx.attemptNo,
                ctx.selection.model().providerId(), ctx.selection.model().supplierCode(), ctx.selection.model().supplierName(),
                ctx.selection.model().supportsCancel(),
                ctx.selection.model().id(), ctx.selection.model().modelCode(),
                ctx.selection.account().accountId(), ctx.selection.account().accountCode(), ctx.selection.account().accountName(),
                ctx.selection.account().balanceScopeCode(), ctx.selection.model().supplierType().name(),
                ctx.firstTokenReceived.get(),
                "SUCCEEDED",
                null,
                httpStatus,
                ctx.parsedUsage.promptTokens(),
                ctx.parsedUsage.cachedInputTokens(),
                ctx.parsedUsage.completionTokens(),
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
                ctx.selection.account().balanceScopeCode(), ctx.selection.model().supplierType().name(),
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
            // 不支持中途取消：后台继续读完（丢弃内容，只统计 token），硬上限到达才强制释放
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
        if (ctx.subscriber != null) ctx.subscriber.cancelSubscription();
        if (ctx.inFlightFuture != null) ctx.inFlightFuture.cancel(true);
        long outEst = tokenEstimator.estimateBytesTokens(ctx.generatedBytes.get());
        long inTok = ctx.parsedUsage != null ? ctx.parsedUsage.promptTokens()
                : (ctx.firstTokenReceived.get() ? ctx.selection.estInputTokens() : 0L);
        long outTok = ctx.parsedUsage != null ? ctx.parsedUsage.completionTokens() : outEst;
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
                ctx.selection.account().balanceScopeCode(), ctx.selection.model().supplierType().name(),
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

    private void publishSupplierFeedbackAsync(AttemptContext ctx, ErrorClassification cls) {
        if ("CLIENT_PARAM_ERROR".equals(cls.feedbackCategory()) || "PRE_SEND_UNAVAILABLE".equals(cls.feedbackCategory())) {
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
                    cls.feedbackCategory(),
                    ctx.selection.schedulingScope(),
                    ctx.firstTokenReceived.get(),
                    cls.retryAfterSeconds(),
                    TimeFormats.now()
            ));
        } catch (Exception ex) {
            log.debug("Async feedback publish failed for req={}: {}", requestId, ex.getMessage());
        }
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

    private static final class AttemptContext {
        final String attemptId;
        final int attemptNo;
        final RoutedSelection selection;
        final LeaseHandle lease;
        final LocalDateTime startTime;
        final AtomicBoolean firstTokenReceived = new AtomicBoolean(false);
        final AtomicBoolean finished = new AtomicBoolean(false);
        final AtomicLong generatedBytes = new AtomicLong(0L);
        volatile String userReservationId;
        volatile String supplierReservationId;
        volatile LocalDateTime quotaWindowStartTime;
        volatile AcquiredResourceHandle acquiredHandle;
        volatile SseLineSubscriber subscriber;
        volatile CompletableFuture<?> inFlightFuture;
        volatile ParsedUsage parsedUsage;

        AttemptContext(String attemptId, int attemptNo, RoutedSelection selection, LeaseHandle lease, LocalDateTime startTime) {
            this.attemptId = attemptId;
            this.attemptNo = attemptNo;
            this.selection = selection;
            this.lease = lease;
            this.startTime = startTime;
        }
    }
}
