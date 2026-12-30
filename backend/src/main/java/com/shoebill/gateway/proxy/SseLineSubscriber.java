package com.shoebill.gateway.proxy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Flow;

public class SseLineSubscriber implements Flow.Subscriber<String> {

    private static final int MAX_PRE_HEADER_LINES = 512;

    public interface StreamEventSink {
        void onUpstreamHttpError(int statusCode);

        void onUpstreamSseData(String payload);

        void onUpstreamStreamError(Throwable error);

        void onUpstreamStreamComplete();
    }

    private final StreamEventSink sink;
    private final Object gateLock = new Object();
    private final List<String> preHeaderLines = new ArrayList<>();
    private final StringBuilder dataBuilder = new StringBuilder();

    private Flow.Subscription subscription;
    private boolean headersReady = false;
    private boolean failedStatus = false;
    private boolean dataEventOpen = false;

    public SseLineSubscriber(StreamEventSink sink) {
        this.sink = sink;
    }

    @Override
    public void onSubscribe(Flow.Subscription subscription) {
        this.subscription = subscription;
        subscription.request(1L);
    }

    public void onUpstreamHeaders(int statusCode) {
        List<String> buffered = null;
        boolean fail = statusCode == 429 || statusCode >= 500 || statusCode >= 400;
        synchronized (gateLock) {
            headersReady = true;
            if (fail) {
                failedStatus = true;
                preHeaderLines.clear();
            } else if (!preHeaderLines.isEmpty()) {
                buffered = new ArrayList<>(preHeaderLines);
                preHeaderLines.clear();
            }
        }
        if (fail) {
            cancelSubscription();
            sink.onUpstreamHttpError(statusCode);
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
        synchronized (gateLock) {
            if (failedStatus) {
                return;
            }
            if (!headersReady) {
                if (preHeaderLines.size() < MAX_PRE_HEADER_LINES) {
                    preHeaderLines.add(line);
                }
            } else {
                processNow = true;
            }
        }
        if (processNow) {
            processLine(line);
        }
        requestOne();
    }

    @Override
    public void onError(Throwable throwable) {
        synchronized (gateLock) {
            if (failedStatus) {
                return;
            }
        }
        sink.onUpstreamStreamError(throwable);
    }

    @Override
    public void onComplete() {
        synchronized (gateLock) {
            if (failedStatus) {
                return;
            }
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
                dataBuilder.setLength(0);
                dataEventOpen = false;
                sink.onUpstreamSseData(payload);
            }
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
