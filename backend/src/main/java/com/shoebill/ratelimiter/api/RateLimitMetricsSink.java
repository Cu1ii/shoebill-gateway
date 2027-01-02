package com.shoebill.ratelimiter.api;

/**
 * 限流排队事件指标回调出口。
 * <p>仅当请求判定为入队且排队消息成功发布到消息队列后触发；直接放行、拒绝及后续队列授权不经过该回调。</p>
 */
public interface RateLimitMetricsSink {
    /**
     * 记录一次成功入队事件。
     *
     * @param modelCode 模型编码
     * @param groupName 资源组名称
     * @param triggerCondition 触发本次入队的原因标识（如用户并发上限、组并发/RPM/TPM 受限）
     */
    void onQueueEnqueued(String modelCode, String groupName, String triggerCondition);
}
