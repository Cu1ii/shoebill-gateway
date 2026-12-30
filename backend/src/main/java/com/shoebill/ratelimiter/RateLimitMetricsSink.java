package com.shoebill.ratelimiter;

public interface RateLimitMetricsSink {
    void onQueueEnqueued(String modelCode, String groupName, String triggerCondition);
}
