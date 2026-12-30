package com.shoebill.gateway.proxy;

import com.shoebill.ratelimiter.LeaseHandle;
import java.net.http.HttpResponse;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

public class PendingRequest {

    public enum LocalState {
        QUEUED,
        RUNNING,
        CANCELLED,
        TIMED_OUT,
        FINISHED
    }

    private final String requestId;
    private final boolean stream;
    private final long enqueuedAtMs;
    private final long deadlineMs;
    private final LeaseHandle lease;
    private final String liteTopic;
    private final SseEmitter emitter;
    private final DeferredResult<ResponseEntity<String>> deferred;
    private final String reasoningEffort;
    private final Object writeLock = new Object();
    private final AtomicReference<LocalState> state = new AtomicReference<>(LocalState.QUEUED);
    private final AtomicBoolean billingFinalized = new AtomicBoolean(false);
    private final AtomicBoolean streamEnded = new AtomicBoolean(false);
    private final AtomicBoolean headersCommitted = new AtomicBoolean(false);

    private volatile ScheduledFuture<?> queueHeartbeatFuture;
    private volatile ScheduledFuture<?> queueDeadlineFuture;
    private volatile ScheduledFuture<?> execTimeoutFuture;
    private volatile ScheduledFuture<?> hardCapFuture;
    private volatile CompletableFuture<HttpResponse<Void>> upstreamStreamFuture;
    private volatile CompletableFuture<HttpResponse<String>> upstreamUnaryFuture;
    private volatile Runnable startUpstreamCallback;
    private volatile Runnable timeoutQueuedCallback;
    private volatile Runnable cancelQueuedCallback;
    private volatile java.util.function.Consumer<Boolean> shutdownAbortCallback;

    public PendingRequest(
            String requestId,
            boolean stream,
            long enqueuedAtMs,
            long deadlineMs,
            LeaseHandle lease,
            String liteTopic,
            SseEmitter emitter,
            DeferredResult<ResponseEntity<String>> deferred
    ) {
        this(requestId, stream, enqueuedAtMs, deadlineMs, lease, liteTopic, emitter, deferred, null);
    }

    public PendingRequest(
            String requestId,
            boolean stream,
            long enqueuedAtMs,
            long deadlineMs,
            LeaseHandle lease,
            String liteTopic,
            SseEmitter emitter,
            DeferredResult<ResponseEntity<String>> deferred,
            String reasoningEffort
    ) {
        this.requestId = requestId;
        this.stream = stream;
        this.enqueuedAtMs = enqueuedAtMs;
        this.deadlineMs = deadlineMs;
        this.lease = lease;
        this.liteTopic = liteTopic;
        this.emitter = emitter;
        this.deferred = deferred;
        this.reasoningEffort = reasoningEffort;
    }

    public String requestId() {
        return requestId;
    }

    public boolean stream() {
        return stream;
    }

    public long enqueuedAtMs() {
        return enqueuedAtMs;
    }

    public long deadlineMs() {
        return deadlineMs;
    }

    public LeaseHandle lease() {
        return lease;
    }

    public String liteTopic() {
        return liteTopic;
    }

    public SseEmitter emitter() {
        return emitter;
    }

    public DeferredResult<ResponseEntity<String>> deferred() {
        return deferred;
    }

    public String reasoningEffort() {
        return reasoningEffort;
    }

    public Object writeLock() {
        return writeLock;
    }

    public LocalState currentState() {
        return state.get();
    }

    public boolean isHeadersCommitted() {
        return headersCommitted.get();
    }

    public void markHeadersCommitted() {
        headersCommitted.set(true);
    }

    public boolean markStreamEnded() {
        return streamEnded.compareAndSet(false, true);
    }

    public boolean isStreamEnded() {
        return streamEnded.get();
    }

    public boolean tryTransitionToRunning() {
        if (System.currentTimeMillis() >= deadlineMs) {
            return false;
        }
        return state.compareAndSet(LocalState.QUEUED, LocalState.RUNNING);
    }

    public boolean forceRunningDirect() {
        return state.compareAndSet(LocalState.QUEUED, LocalState.RUNNING);
    }

    public boolean markQueueCancelledOrTimedOut(boolean timeout) {
        LocalState next = timeout ? LocalState.TIMED_OUT : LocalState.CANCELLED;
        return state.compareAndSet(LocalState.QUEUED, next);
    }

    public boolean markFinishedOnce() {
        while (true) {
            LocalState cur = state.get();
            if (cur == LocalState.QUEUED || cur == LocalState.FINISHED) {
                return false;
            }
            if (state.compareAndSet(cur, LocalState.FINISHED)) {
                return billingFinalized.compareAndSet(false, true);
            }
        }
    }

    public boolean claimBillingOnce() {
        return billingFinalized.compareAndSet(false, true);
    }

    public void setQueueHeartbeatFuture(ScheduledFuture<?> future) {
        this.queueHeartbeatFuture = future;
    }

    public void setQueueDeadlineFuture(ScheduledFuture<?> future) {
        this.queueDeadlineFuture = future;
    }

    public void cancelQueueTimers() {
        ScheduledFuture<?> hb = this.queueHeartbeatFuture;
        if (hb != null) {
            hb.cancel(false);
        }
        ScheduledFuture<?> dl = this.queueDeadlineFuture;
        if (dl != null) {
            dl.cancel(false);
        }
    }

    public void setExecTimeoutFuture(ScheduledFuture<?> future) {
        this.execTimeoutFuture = future;
    }

    public void setHardCapFuture(ScheduledFuture<?> future) {
        this.hardCapFuture = future;
    }

    public void cancelExecTimers() {
        ScheduledFuture<?> ef = this.execTimeoutFuture;
        if (ef != null) {
            ef.cancel(false);
        }
        ScheduledFuture<?> hc = this.hardCapFuture;
        if (hc != null) {
            hc.cancel(false);
        }
    }

    public void setUpstreamStreamFuture(CompletableFuture<HttpResponse<Void>> future) {
        this.upstreamStreamFuture = future;
    }

    public void setUpstreamUnaryFuture(CompletableFuture<HttpResponse<String>> future) {
        this.upstreamUnaryFuture = future;
    }

    public void cancelUpstreamFutures() {
        CompletableFuture<HttpResponse<Void>> sf = this.upstreamStreamFuture;
        if (sf != null) {
            sf.cancel(true);
        }
        CompletableFuture<HttpResponse<String>> uf = this.upstreamUnaryFuture;
        if (uf != null) {
            uf.cancel(true);
        }
    }

    public void setStartUpstreamCallback(Runnable callback) {
        this.startUpstreamCallback = callback;
    }

    public void startUpstreamAsync() {
        Runnable cb = this.startUpstreamCallback;
        if (cb != null) {
            cb.run();
        }
    }

    public void setQueueTerminationCallbacks(Runnable cancelQueuedCallback, Runnable timeoutQueuedCallback) {
        this.cancelQueuedCallback = cancelQueuedCallback;
        this.timeoutQueuedCallback = timeoutQueuedCallback;
    }

    public void triggerQueuedCancel() {
        Runnable cb = this.cancelQueuedCallback;
        if (cb != null) {
            cb.run();
        }
    }

    public void triggerQueuedTimeout() {
        Runnable cb = this.timeoutQueuedCallback;
        if (cb != null) {
            cb.run();
        }
    }

    public void setShutdownAbortCallback(java.util.function.Consumer<Boolean> callback) {
        this.shutdownAbortCallback = callback;
    }

    public void triggerShutdownAbort(boolean forceStop) {
        java.util.function.Consumer<Boolean> cb = this.shutdownAbortCallback;
        if (cb != null) {
            cb.accept(forceStop);
        }
    }
}
