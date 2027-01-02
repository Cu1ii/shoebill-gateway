package com.shoebill.supplier.internal.extension;

import java.net.http.HttpHeaders;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 通用 SSE 行解析器：同时支持 {@code event:} 和 {@code data:} 行（兼容 OpenAI Chat 与 Responses 事件格式）。
 */
public class SupplierSseLineSubscriber implements Flow.Subscriber<String> {

    private static final int MAX_PRE_HEADER_LINES = 512;
    private static final int MAX_ERROR_BODY_CHARS = 16_384;

    public interface StreamEventSink {
        void onUpstreamHttpError(int statusCode, HttpHeaders headers, String errorBody);

        void onUpstreamSseEvent(String eventName, String payload);

        void onUpstreamStreamError(Throwable error);

        void onUpstreamStreamComplete();
    }

    private final StreamEventSink sink;
    private final Object gateLock = new Object();
    private final List<String> preHeaderLines = new ArrayList<>();
    private final StringBuilder dataBuilder = new StringBuilder();
    private final StringBuilder errorBodyBuilder = new StringBuilder();
    private final AtomicBoolean errorNotified = new AtomicBoolean(false);

    private String currentEventName = "";
    private Flow.Subscription subscription;
    private boolean headersReady = false;
    private boolean failedStatus = false;
    private int failedStatusCode = 0;
    private HttpHeaders failedHeaders;
    private boolean dataEventOpen = false;

    public SupplierSseLineSubscriber(StreamEventSink sink) {
        this.sink = sink;
    }

    @Override
    public void onSubscribe(Flow.Subscription subscription) {
        this.subscription = subscription;
        subscription.request(1L);
    }

    public void onUpstreamHeaders(int statusCode, HttpHeaders headers) {
        List<String> buffered = null;
        boolean fail = statusCode >= 400;
        synchronized (gateLock) {
            headersReady = true;
            if (fail) {
                failedStatus = true;
                failedStatusCode = statusCode;
                failedHeaders = headers;
                if (!preHeaderLines.isEmpty()) {
                    for (String line : preHeaderLines) {
                        appendErrorLine(line);
                    }
                    preHeaderLines.clear();
                }
            } else if (!preHeaderLines.isEmpty()) {
                buffered = new ArrayList<>(preHeaderLines);
                preHeaderLines.clear();
            }
        }
        if (fail) {
            requestOne();
            return;
        }
        if (buffered != null) {
            for (String line : buffered) {
                processLine(line);
            }
        }
        requestOne();
    }

    @Override
    public void onNext(String line) {
        boolean processNow = false;
        boolean notifyErrorNow = false;
        synchronized (gateLock) {
            if (failedStatus) {
                appendErrorLine(line);
                if (errorBodyBuilder.length() >= MAX_ERROR_BODY_CHARS) {
                    notifyErrorNow = errorNotified.compareAndSet(false, true);
                }
            } else if (!headersReady) {
                if (preHeaderLines.size() < MAX_PRE_HEADER_LINES) {
                    preHeaderLines.add(line);
                }
            } else {
                processNow = true;
            }
        }
        if (notifyErrorNow) {
            cancelSubscription();
            sink.onUpstreamHttpError(failedStatusCode, failedHeaders, errorBodyBuilder.toString());
            return;
        }
        if (processNow) {
            processLine(line);
        }
        requestOne();
    }

    @Override
    public void onError(Throwable throwable) {
        boolean wasFailed;
        int code;
        HttpHeaders hdrs;
        String errBody;
        synchronized (gateLock) {
            wasFailed = failedStatus;
            code = failedStatusCode;
            hdrs = failedHeaders;
            errBody = errorBodyBuilder.toString();
        }
        if (wasFailed) {
            if (errorNotified.compareAndSet(false, true)) {
                sink.onUpstreamHttpError(code, hdrs, errBody);
            }
            return;
        }
        sink.onUpstreamStreamError(throwable);
    }

    @Override
    public void onComplete() {
        boolean wasFailed;
        int code;
        HttpHeaders hdrs;
        String errBody;
        synchronized (gateLock) {
            wasFailed = failedStatus;
            code = failedStatusCode;
            hdrs = failedHeaders;
            errBody = errorBodyBuilder.toString();
        }
        if (wasFailed) {
            if (errorNotified.compareAndSet(false, true)) {
                sink.onUpstreamHttpError(code, hdrs, errBody);
            }
            return;
        }
        processLine("");
        sink.onUpstreamStreamComplete();
    }

    public void cancelSubscription() {
        Flow.Subscription sub = this.subscription;
        if (sub != null) {
            sub.cancel();
        }
    }

    private void appendErrorLine(String line) {
        if (line != null && errorBodyBuilder.length() < MAX_ERROR_BODY_CHARS) {
            errorBodyBuilder.append(line).append('\n');
        }
    }

    private void requestOne() {
        Flow.Subscription sub = this.subscription;
        if (sub != null) {
            sub.request(1L);
        }
    }

    private void processLine(String line) {
        if (line == null || line.startsWith(":")) {
            return;
        }
        if (line.isEmpty()) {
            if (dataEventOpen) {
                String payload = dataBuilder.toString();
                String event = currentEventName;
                dataBuilder.setLength(0);
                currentEventName = "";
                dataEventOpen = false;
                sink.onUpstreamSseEvent(event, payload);
            } else {
                currentEventName = "";
            }
            return;
        }
        if (line.startsWith("event:")) {
            String value = line.substring(6).trim();
            currentEventName = value;
            return;
        }
        if (line.startsWith("data:")) {
            String value = line.substring(5);
            if (!value.isEmpty() && value.charAt(0) == ' ') {
                value = value.substring(1);
            }
            if (dataEventOpen) {
                dataBuilder.append('\n');
            }
            dataBuilder.append(value);
            dataEventOpen = true;
        }
    }
}
