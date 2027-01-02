package com.shoebill.supplier.internal.extension;

import com.alibaba.cola.extension.BizScenario;
import com.alibaba.cola.extension.ExtensionExecutor;
import com.shoebill.common.util.TimeFormats;
import com.shoebill.supplier.dto.CredentialStatus;
import com.shoebill.supplier.api.SupplierInvocationApi;
import com.shoebill.supplier.dto.SupplierModelView;
import com.shoebill.supplier.api.SupplierPoolApi;
import com.shoebill.supplier.dto.SupplierRequest;
import com.shoebill.supplier.dto.SupplierResponse;
import com.shoebill.supplier.dto.SupplierResponse.ErrorCategory;
import com.shoebill.supplier.dto.SupplierResponse.ImpactScope;
import com.shoebill.supplier.dto.SupplierResponse.Terminal;
import com.shoebill.supplier.dto.SupplierResponse.TerminalStatus;
import com.shoebill.supplier.api.UpstreamEntitlementSyncAdapter.EntitlementObservation;
import com.shoebill.supplier.internal.extension.ExtensionModels.CredentialAuthContext;
import com.shoebill.supplier.internal.extension.ExtensionModels.EntitlementObserveContext;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamErrorResult;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamInvokeContext;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamParseState;
import com.shoebill.supplier.internal.mapper.UpstreamEntitlementWindowMapper;
import com.shoebill.supplier.internal.mapper.entity.UpstreamEntitlementWindowRow;
import com.shoebill.supplier.internal.service.SupplierControlledHttpInvoker;
import com.shoebill.supplier.internal.service.SupplierReadRepository;
import com.shoebill.supplier.internal.service.SupplierReadRepository.AccountRecord;
import com.shoebill.supplier.internal.service.SupplierReadRepository.CredentialMaterial;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 单次上游调用编排服务：执行前置归属/凭证检查、按 COLA 扩展点组装与解析协议、
 * 保证首个有效输出语义与单次 {@link Terminal} 收敛。不自行换号、换供应商或隐式重放。
 */
@Service
public class SupplierInvocationService implements SupplierInvocationApi {

    private static final Logger log = LoggerFactory.getLogger(SupplierInvocationService.class);

    private final SupplierReadRepository readRepository;
    private final SupplierPoolApi supplierPoolApi;
    private final SupplierControlledHttpInvoker httpInvoker;
    private final ExtensionExecutor extensionExecutor;
    private final UpstreamEntitlementWindowMapper entitlementMapper;
    private final Optional<CredentialExpiryGuard> credentialExpiryGuard;

    public SupplierInvocationService(
            SupplierReadRepository readRepository,
            SupplierPoolApi supplierPoolApi,
            SupplierControlledHttpInvoker httpInvoker,
            ExtensionExecutor extensionExecutor,
            UpstreamEntitlementWindowMapper entitlementMapper,
            Optional<CredentialExpiryGuard> credentialExpiryGuard
    ) {
        this.readRepository = readRepository;
        this.supplierPoolApi = supplierPoolApi;
        this.httpInvoker = httpInvoker;
        this.extensionExecutor = extensionExecutor;
        this.entitlementMapper = entitlementMapper;
        this.credentialExpiryGuard = credentialExpiryGuard == null ? Optional.empty() : credentialExpiryGuard;
    }

    @Override
    public SupplierInvocation invoke(SupplierRequest request, Consumer<SupplierResponse> sink) {
        String attemptId = request.attemptId();
        CompletableFuture<Terminal> done = new CompletableFuture<>();
        AtomicBoolean terminalEmitted = new AtomicBoolean(false);
        AtomicBoolean firstValidSent = new AtomicBoolean(false);
        AtomicBoolean sentToUpstream = new AtomicBoolean(false);
        AtomicBoolean cancelled = new AtomicBoolean(false);

        if (request.reservationId() == null || !supplierPoolApi.verifyReservationOwner(request.reservationId(), request.accountCode())) {
            return immediateTerminal(sink, done, terminalEmitted, attemptId,
                    TerminalStatus.FAILED, false, false,
                    ErrorCategory.CREDENTIAL_UNAVAILABLE, ImpactScope.ACCOUNT,
                    null, 0, null, "Reservation handle does not match target account");
        }

        ProviderRecord provider = readRepository.findProviderByCode(request.supplierCode()).orElse(null);
        AccountRecord account = readRepository.findAccountByCode(request.accountCode()).orElse(null);
        if (provider == null || account == null || account.providerId() != provider.id()) {
            return immediateTerminal(sink, done, terminalEmitted, attemptId,
                    TerminalStatus.FAILED, false, false,
                    ErrorCategory.CREDENTIAL_UNAVAILABLE, ImpactScope.ACCOUNT,
                    null, 0, null, "Supplier or account mismatch");
        }
        if (!provider.upstreamProtocol().supports(request.requestProtocol())) {
            return immediateTerminal(sink, done, terminalEmitted, attemptId,
                    TerminalStatus.FAILED, false, false,
                    ErrorCategory.CLIENT_PARAM_ERROR, ImpactScope.REQUEST,
                    null, 400, null, "Upstream protocol does not support client protocol");
        }

        SupplierModelView model = readRepository.findModelBySupplierModelCode(
                provider.providerCode() + "/" + request.modelCode()).orElse(null);
        if (model == null) {
            return immediateTerminal(sink, done, terminalEmitted, attemptId,
                    TerminalStatus.FAILED, false, false,
                    ErrorCategory.CLIENT_PARAM_ERROR, ImpactScope.REQUEST,
                    null, 404, null, "Supplier model not found");
        }

        CredentialMaterial credential = readRepository.findActiveCredential(account.accountCode()).orElse(null);
        if (credential == null
                || credential.credentialStatus() == CredentialStatus.REAUTH_REQUIRED
                || (credential.expiresTime() != null && !credential.expiresTime().isAfter(LocalDateTime.now()))) {
            // 仍触发一次过期检查钩子以便任务 8 补偿投递刷新
            if (credential != null) {
                credentialExpiryGuard.ifPresent(g -> g.checkBeforeInvoke(account, credential));
            }
            return immediateTerminal(sink, done, terminalEmitted, attemptId,
                    TerminalStatus.FAILED, false, false,
                    ErrorCategory.CREDENTIAL_UNAVAILABLE, ImpactScope.ACCOUNT,
                    null, 0, null, "Active credential unavailable or expired");
        }
        if (credentialExpiryGuard.isPresent() && !credentialExpiryGuard.get().checkBeforeInvoke(account, credential)) {
            return immediateTerminal(sink, done, terminalEmitted, attemptId,
                    TerminalStatus.FAILED, false, false,
                    ErrorCategory.CREDENTIAL_UNAVAILABLE, ImpactScope.ACCOUNT,
                    null, 0, null, "Credential expiring soon, refresh triggered");
        }

        Duration timeout = computeRemainingTimeout(request.deadline());
        if (timeout.isZero() || timeout.isNegative()) {
            return immediateTerminal(sink, done, terminalEmitted, attemptId,
                    TerminalStatus.FAILED, false, false,
                    ErrorCategory.TIMEOUT, ImpactScope.REQUEST,
                    null, 504, null, "Request deadline already elapsed");
        }

        BizScenario protocolScenario = BizScenario.valueOf(provider.upstreamProtocol().name());
        BizScenario authScenario = BizScenario.valueOf(provider.authType().name(), provider.upstreamProtocol().name());
        BizScenario entitleScenario = BizScenario.valueOf("ENTITLEMENT", provider.upstreamProtocol().name());

        UpstreamProtocolExtPt protocolExt = extensionExecutor.execute(
                UpstreamProtocolExtPt.class, protocolScenario, ext -> ext);
        boolean upstreamStream = protocolExt.forceUpstreamStream(request.stream());
        UpstreamInvokeContext invokeCtx = new UpstreamInvokeContext(
                request.requestId(),
                attemptId,
                provider,
                model.upstreamModel(),
                account,
                request.requestProtocol(),
                request.body(),
                upstreamStream,
                request.sessionAffinityKey(),
                timeout
        );

        HttpRequest httpRequest;
        try {
            HttpRequest.Builder reqBuilder = protocolExt.buildHttpRequest(invokeCtx);
            CredentialAuthContext authCtx = new CredentialAuthContext(provider, account, credential, reqBuilder);
            extensionExecutor.executeVoid(CredentialAuthExtPt.class, authScenario, ext -> ext.applyAuth(authCtx));
            httpRequest = reqBuilder.build();
        } catch (Exception ex) {
            return immediateTerminal(sink, done, terminalEmitted, attemptId,
                    TerminalStatus.FAILED, false, false,
                    ErrorCategory.CLIENT_PARAM_ERROR, ImpactScope.REQUEST,
                    null, 0, null, "Failed preparing upstream request");
        }

        UpstreamParseState parseState = new UpstreamParseState(attemptId, 0L);
        safeEmit(sink, new SupplierResponse.Started(attemptId));
        sentToUpstream.set(true);

        if (upstreamStream) {
            return invokeStream(
                    httpRequest, protocolExt, entitleScenario, provider, account,
                    parseState, sink, done, terminalEmitted, firstValidSent, sentToUpstream, cancelled);
        } else {
            return invokeNonStream(
                    httpRequest, protocolExt, entitleScenario, provider, account,
                    parseState, sink, done, terminalEmitted, firstValidSent, sentToUpstream, cancelled);
        }
    }

    private SupplierInvocation invokeStream(
            HttpRequest httpRequest,
            UpstreamProtocolExtPt protocolExt,
            BizScenario entitleScenario,
            ProviderRecord provider,
            AccountRecord account,
            UpstreamParseState parseState,
            Consumer<SupplierResponse> sink,
            CompletableFuture<Terminal> done,
            AtomicBoolean terminalEmitted,
            AtomicBoolean firstValidSent,
            AtomicBoolean sentToUpstream,
            AtomicBoolean cancelled
    ) {
        String attemptId = parseState.attemptId();
        SupplierSseLineSubscriber subscriber = new SupplierSseLineSubscriber(new SupplierSseLineSubscriber.StreamEventSink() {
            @Override
            public void onUpstreamHttpError(int statusCode, HttpHeaders headers, String errorBody) {
                observeEntitlements(entitleScenario, provider, account, statusCode, headers);
                UpstreamErrorResult err = protocolExt.classifyError(statusCode, headers, errorBody);
                emitTerminal(sink, done, terminalEmitted, new Terminal(
                        attemptId,
                        TerminalStatus.FAILED,
                        parseState.getLastUsage(),
                        sentToUpstream.get(),
                        firstValidSent.get(),
                        err.category(),
                        err.scope(),
                        err.retryAfter(),
                        err.upstreamHttpStatus(),
                        parseState.getFinishReason(),
                        err.detailMessage()
                ));
            }

            @Override
            public void onUpstreamSseEvent(String eventName, String payload) {
                if (terminalEmitted.get()) {
                    return;
                }
                List<SupplierResponse> parsed = protocolExt.parseStreamEvent(eventName, payload, parseState);
                for (SupplierResponse item : parsed) {
                    emitWithFirstValidGate(sink, firstValidSent, attemptId, item);
                }
                Terminal override = parseState.getTerminalOverride();
                if (override != null) {
                    emitTerminal(sink, done, terminalEmitted, new Terminal(
                            attemptId,
                            override.status(),
                            override.usageOrNull() != null ? override.usageOrNull() : parseState.getLastUsage(),
                            sentToUpstream.get(),
                            firstValidSent.get(),
                            override.category(),
                            override.scope(),
                            override.retryAfter(),
                            override.upstreamHttpStatus(),
                            override.finishReason() != null ? override.finishReason() : parseState.getFinishReason(),
                            override.detailMessage()
                    ));
                }
            }

            @Override
            public void onUpstreamStreamError(Throwable error) {
                if (cancelled.get()) {
                    emitTerminal(sink, done, terminalEmitted, new Terminal(
                            attemptId, TerminalStatus.CANCELLED, parseState.getLastUsage(),
                            sentToUpstream.get(), firstValidSent.get(),
                            ErrorCategory.CANCELLED, ImpactScope.REQUEST,
                            null, 0, parseState.getFinishReason(), "Cancelled"));
                    return;
                }
                UpstreamErrorResult err = SupplierErrorClassifier.classifyTransportFailure(error);
                emitTerminal(sink, done, terminalEmitted, new Terminal(
                        attemptId, TerminalStatus.FAILED, parseState.getLastUsage(),
                        sentToUpstream.get(), firstValidSent.get(),
                        err.category(), err.scope(),
                        err.retryAfter(), 0, parseState.getFinishReason(), err.detailMessage()));
            }

            @Override
            public void onUpstreamStreamComplete() {
                if (cancelled.get()) {
                    emitTerminal(sink, done, terminalEmitted, new Terminal(
                            attemptId, TerminalStatus.CANCELLED, parseState.getLastUsage(),
                            sentToUpstream.get(), firstValidSent.get(),
                            ErrorCategory.CANCELLED, ImpactScope.REQUEST,
                            null, 200, parseState.getFinishReason(), "Cancelled"));
                    return;
                }
                emitTerminal(sink, done, terminalEmitted, new Terminal(
                        attemptId, TerminalStatus.COMPLETED, parseState.getLastUsage(),
                        sentToUpstream.get(), firstValidSent.get(),
                        ErrorCategory.NONE, ImpactScope.REQUEST,
                        null, 200, parseState.getFinishReason(), null));
            }
        });

        HttpResponse.BodyHandler<Void> handler = responseInfo -> {
            observeEntitlements(entitleScenario, provider, account, responseInfo.statusCode(), responseInfo.headers());
            subscriber.onUpstreamHeaders(responseInfo.statusCode(), responseInfo.headers());
            return HttpResponse.BodySubscribers.fromLineSubscriber(subscriber);
        };

        CompletableFuture<HttpResponse<Void>> fut = httpInvoker.sendRawStream(httpRequest, handler);
        fut.whenComplete((resp, err) -> {
            if (err != null && !terminalEmitted.get()) {
                if (cancelled.get()) {
                    emitTerminal(sink, done, terminalEmitted, new Terminal(
                            attemptId, TerminalStatus.CANCELLED, parseState.getLastUsage(),
                            sentToUpstream.get(), firstValidSent.get(),
                            ErrorCategory.CANCELLED, ImpactScope.REQUEST,
                            null, 0, parseState.getFinishReason(), "Cancelled"));
                } else {
                    UpstreamErrorResult cls = SupplierErrorClassifier.classifyTransportFailure(err);
                    emitTerminal(sink, done, terminalEmitted, new Terminal(
                            attemptId, TerminalStatus.FAILED, parseState.getLastUsage(),
                            sentToUpstream.get(), firstValidSent.get(),
                            cls.category(), cls.scope(),
                            cls.retryAfter(), 0, parseState.getFinishReason(), cls.detailMessage()));
                }
            }
        });

        return new SupplierInvocation() {
            @Override
            public void cancel() {
                if (cancelled.compareAndSet(false, true)) {
                    subscriber.cancelSubscription();
                    fut.cancel(true);
                    emitTerminal(sink, done, terminalEmitted, new Terminal(
                            attemptId, TerminalStatus.CANCELLED, parseState.getLastUsage(),
                            sentToUpstream.get(), firstValidSent.get(),
                            ErrorCategory.CANCELLED, ImpactScope.REQUEST,
                            null, 0, parseState.getFinishReason(), "Cancelled by caller"));
                }
            }

            @Override
            public CompletableFuture<Terminal> done() {
                return done;
            }
        };
    }

    private SupplierInvocation invokeNonStream(
            HttpRequest httpRequest,
            UpstreamProtocolExtPt protocolExt,
            BizScenario entitleScenario,
            ProviderRecord provider,
            AccountRecord account,
            UpstreamParseState parseState,
            Consumer<SupplierResponse> sink,
            CompletableFuture<Terminal> done,
            AtomicBoolean terminalEmitted,
            AtomicBoolean firstValidSent,
            AtomicBoolean sentToUpstream,
            AtomicBoolean cancelled
    ) {
        String attemptId = parseState.attemptId();
        CompletableFuture<HttpResponse<String>> fut = httpInvoker.sendRawNonStream(httpRequest);
        fut.whenComplete((resp, err) -> {
            if (err != null) {
                if (cancelled.get()) {
                    emitTerminal(sink, done, terminalEmitted, new Terminal(
                            attemptId, TerminalStatus.CANCELLED, parseState.getLastUsage(),
                            sentToUpstream.get(), firstValidSent.get(),
                            ErrorCategory.CANCELLED, ImpactScope.REQUEST,
                            null, 0, null, "Cancelled"));
                } else {
                    UpstreamErrorResult cls = SupplierErrorClassifier.classifyTransportFailure(err);
                    emitTerminal(sink, done, terminalEmitted, new Terminal(
                            attemptId, TerminalStatus.FAILED, parseState.getLastUsage(),
                            sentToUpstream.get(), firstValidSent.get(),
                            cls.category(), cls.scope(),
                            cls.retryAfter(), 0, null, cls.detailMessage()));
                }
                return;
            }
            int code = resp.statusCode();
            observeEntitlements(entitleScenario, provider, account, code, resp.headers());
            if (code >= 400) {
                UpstreamErrorResult cls = protocolExt.classifyError(code, resp.headers(), resp.body());
                emitTerminal(sink, done, terminalEmitted, new Terminal(
                        attemptId, TerminalStatus.FAILED, null,
                        sentToUpstream.get(), firstValidSent.get(),
                        cls.category(), cls.scope(),
                        cls.retryAfter(), cls.upstreamHttpStatus(), null, cls.detailMessage()));
                return;
            }
            try {
                List<SupplierResponse> parsed = protocolExt.parseFullBody(resp.body(), parseState);
                for (SupplierResponse item : parsed) {
                    emitWithFirstValidGate(sink, firstValidSent, attemptId, item);
                }
                Terminal override = parseState.getTerminalOverride();
                if (override != null) {
                    emitTerminal(sink, done, terminalEmitted, override);
                } else {
                    emitTerminal(sink, done, terminalEmitted, new Terminal(
                            attemptId, TerminalStatus.COMPLETED, parseState.getLastUsage(),
                            sentToUpstream.get(), firstValidSent.get(),
                            ErrorCategory.NONE, ImpactScope.REQUEST,
                            null, code, parseState.getFinishReason(), null));
                }
            } catch (Exception parseEx) {
                UpstreamErrorResult cls = SupplierErrorClassifier.classifyTransportFailure(parseEx);
                emitTerminal(sink, done, terminalEmitted, new Terminal(
                        attemptId, TerminalStatus.FAILED, parseState.getLastUsage(),
                        sentToUpstream.get(), firstValidSent.get(),
                        cls.category(), cls.scope(),
                        null, code, null, cls.detailMessage()));
            }
        });

        return new SupplierInvocation() {
            @Override
            public void cancel() {
                if (cancelled.compareAndSet(false, true)) {
                    fut.cancel(true);
                    emitTerminal(sink, done, terminalEmitted, new Terminal(
                            attemptId, TerminalStatus.CANCELLED, parseState.getLastUsage(),
                            sentToUpstream.get(), firstValidSent.get(),
                            ErrorCategory.CANCELLED, ImpactScope.REQUEST,
                            null, 0, null, "Cancelled by caller"));
                }
            }

            @Override
            public CompletableFuture<Terminal> done() {
                return done;
            }
        };
    }

    private void observeEntitlements(
            BizScenario entitleScenario,
            ProviderRecord provider,
            AccountRecord account,
            int statusCode,
            HttpHeaders headers
    ) {
        if (headers == null) {
            return;
        }
        try {
            EntitlementObserveContext ctx = new EntitlementObserveContext(provider, account, statusCode, headers);
            List<EntitlementObservation> obs = extensionExecutor.execute(
                    EntitlementObserveExtPt.class, entitleScenario, ext -> ext.observeFromHeaders(ctx));
            if (obs == null || obs.isEmpty()) {
                return;
            }
            for (EntitlementObservation item : obs) {
                UpstreamEntitlementWindowRow row = new UpstreamEntitlementWindowRow();
                row.setBalanceScopeCode(account.balanceScopeCode());
                row.setAccountId(account.id());
                row.setResourceCode(item.resourceCode());
                row.setWindowCode(item.windowCode());
                row.setUnit(item.unit());
                row.setUsedValue(item.usedValue());
                row.setLimitValue(item.limitValue());
                row.setUsedPercent(item.usedPercent());
                row.setResetTime(item.resetTime());
                row.setObservedTime(TimeFormats.now());
                row.setSourceType(item.sourceType());
                row.setStatus(item.status());
                entitlementMapper.upsert(row);
            }
        } catch (Exception ex) {
            log.debug("Entitlement header observation skipped for account={}: {}", account.accountCode(), ex.getMessage());
        }
    }

    private static void emitWithFirstValidGate(
            Consumer<SupplierResponse> sink,
            AtomicBoolean firstValidSent,
            String attemptId,
            SupplierResponse item
    ) {
        if (item instanceof SupplierResponse.FirstValidOutput) {
            if (firstValidSent.compareAndSet(false, true)) {
                safeEmit(sink, item);
            }
            return;
        }
        boolean isValidOutput = item instanceof SupplierResponse.TextDelta
                || item instanceof SupplierResponse.ReasoningDelta
                || item instanceof SupplierResponse.ToolCallDelta
                || item instanceof SupplierResponse.StructuredResult;
        if (isValidOutput && firstValidSent.compareAndSet(false, true)) {
            safeEmit(sink, new SupplierResponse.FirstValidOutput(attemptId));
        }
        safeEmit(sink, item);
    }

    private static SupplierInvocation immediateTerminal(
            Consumer<SupplierResponse> sink,
            CompletableFuture<Terminal> done,
            AtomicBoolean terminalEmitted,
            String attemptId,
            TerminalStatus status,
            boolean sentToUpstream,
            boolean validOutputProduced,
            ErrorCategory category,
            ImpactScope scope,
            Duration retryAfter,
            int httpStatus,
            String finishReason,
            String detail
    ) {
        Terminal t = new Terminal(
                attemptId, status, null, sentToUpstream, validOutputProduced,
                category, scope, retryAfter, httpStatus, finishReason, detail);
        emitTerminal(sink, done, terminalEmitted, t);
        return new SupplierInvocation() {
            @Override
            public void cancel() {
                // 已终态
            }

            @Override
            public CompletableFuture<Terminal> done() {
                return done;
            }
        };
    }

    private static void emitTerminal(
            Consumer<SupplierResponse> sink,
            CompletableFuture<Terminal> done,
            AtomicBoolean terminalEmitted,
            Terminal terminal
    ) {
        if (terminalEmitted.compareAndSet(false, true)) {
            safeEmit(sink, terminal);
            done.complete(terminal);
        }
    }

    private static void safeEmit(Consumer<SupplierResponse> sink, SupplierResponse response) {
        if (sink != null && response != null) {
            sink.accept(response);
        }
    }

    private static Duration computeRemainingTimeout(Instant deadline) {
        if (deadline == null) {
            return Duration.ofSeconds(60);
        }
        return Duration.between(Instant.now(), deadline);
    }
}
