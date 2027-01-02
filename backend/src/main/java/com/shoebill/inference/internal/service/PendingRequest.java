package com.shoebill.inference.internal.service;

import com.shoebill.ratelimiter.dto.LeaseHandle;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 单个在途准入请求的本地上下文与状态载体，跟踪排队/运行状态、租约句柄、当前路由选择、重试次数与排队定时器。
 * <p>核心不变量：</p>
 * <ul>
 *   <li>本地状态通过 {@link AtomicReference} 的 CAS 操作迁移：QUEUED 可原子流转至 RUNNING、CANCELLED 或 TIMED_OUT，
 *       RUNNING 在故障转移重新排队时可流转回 QUEUED，避免超时、取消与放行并发触发重复副作用。</li>
 *   <li>排队超时、排队取消与上游启动动作均委托给外部注册的回调处理器执行；排队定时器在请求结束时统一取消。</li>
 * </ul>
 */
public class PendingRequest {

    public enum LocalState {
        QUEUED,
        RUNNING,
        CANCELLED,
        TIMED_OUT,
        FINISHED
    }

    private final String requestId;
    private final String liteTopic;
    private final InferenceRouter.RoutedSelection initialSelection;
    private final long createTimeMs;
    private final long deadlineMs;
    private final AtomicReference<LocalState> state;
    private volatile LeaseHandle lease;
    private volatile InferenceRouter.RoutedSelection activeSelection;
    private volatile int attemptNo = 1;
    private volatile String activeLeaseRequestId;

    private volatile ScheduledFuture<?> timeoutFuture;
    private volatile ScheduledFuture<?> heartbeatFuture;
    private volatile ChatStreamSession session;
    private volatile Runnable queuedTimeoutHandler;
    private volatile Runnable queuedCancelHandler;
    private volatile Runnable upstreamStartHandler;

    public PendingRequest(
            String requestId,
            String liteTopic,
            LeaseHandle lease,
            InferenceRouter.RoutedSelection selection,
            long createTimeMs,
            long deadlineMs,
            LocalState initialState
    ) {
        this.requestId = requestId;
        this.activeLeaseRequestId = requestId;
        this.liteTopic = liteTopic;
        this.lease = lease;
        this.initialSelection = selection;
        this.activeSelection = selection;
        this.createTimeMs = createTimeMs;
        this.deadlineMs = deadlineMs;
        this.state = new AtomicReference<>(initialState);
    }

    public String requestId() { return requestId; }
    public String liteTopic() { return liteTopic; }
    public LeaseHandle lease() { return lease; }
    public void setLease(LeaseHandle lease) { this.lease = lease; }
    public InferenceRouter.RoutedSelection initialSelection() { return initialSelection; }
    public InferenceRouter.RoutedSelection activeSelection() { return activeSelection; }
    public void setActiveSelection(InferenceRouter.RoutedSelection s) { this.activeSelection = s; }
    public int attemptNo() { return attemptNo; }
    public void setAttemptNo(int attemptNo) { this.attemptNo = attemptNo; }
    public String activeLeaseRequestId() { return activeLeaseRequestId; }
    public void setActiveLeaseRequestId(String id) { this.activeLeaseRequestId = id; }
    public long createTimeMs() { return createTimeMs; }
    public long deadlineMs() { return deadlineMs; }
    public LocalState currentState() { return state.get(); }

    public boolean tryTransitionToRunning() {
        return state.compareAndSet(LocalState.QUEUED, LocalState.RUNNING);
    }

    public boolean tryTransitionToQueuedForFailover() {
        return state.compareAndSet(LocalState.RUNNING, LocalState.QUEUED);
    }

    /** 仅当当前处于 QUEUED 时原子迁移到指定终态（CANCELLED 或 TIMED_OUT），保证排队终态回调只执行一次。 */
    public boolean tryTransitionQueuedTo(LocalState terminal) {
        return state.compareAndSet(LocalState.QUEUED, terminal);
    }

    public void markFinished() {
        state.set(LocalState.FINISHED);
    }

    public void attachQueueTimers(ScheduledFuture<?> timeoutFuture, ScheduledFuture<?> heartbeatFuture) {
        this.timeoutFuture = timeoutFuture;
        this.heartbeatFuture = heartbeatFuture;
    }

    public void cancelQueueTimers() {
        if (timeoutFuture != null) timeoutFuture.cancel(false);
        if (heartbeatFuture != null) heartbeatFuture.cancel(false);
    }

    public void attachSession(ChatStreamSession session) {
        this.session = session;
    }

    public ChatStreamSession session() {
        return session;
    }

    public void setHandlers(
            Runnable queuedTimeoutHandler,
            Runnable queuedCancelHandler,
            Runnable upstreamStartHandler
    ) {
        this.queuedTimeoutHandler = queuedTimeoutHandler;
        this.queuedCancelHandler = queuedCancelHandler;
        this.upstreamStartHandler = upstreamStartHandler;
    }

    public void triggerQueuedTimeout() {
        if (queuedTimeoutHandler != null) queuedTimeoutHandler.run();
    }

    public void triggerQueuedCancel() {
        if (queuedCancelHandler != null) queuedCancelHandler.run();
    }

    public void startUpstreamAsync() {
        if (upstreamStartHandler != null) upstreamStartHandler.run();
    }

    public void triggerShutdownAbort(boolean force) {
        ChatStreamSession s = this.session;
        if (s != null) {
            s.abortOnShutdown(force);
        }
    }
}
