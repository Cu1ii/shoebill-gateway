package com.shoebill.reporter.api;

import java.util.List;
import java.util.Map;
import com.shoebill.reporter.dto.ActiveSlotSnapshot;
import com.shoebill.reporter.dto.CapacityGaugeRow;
import com.shoebill.reporter.dto.LiveStatusView;
import com.shoebill.reporter.dto.RequestMetricEvent;

/**
 * 指标上报门面：统一接收请求结果、服务限流、排队与上游 429 事件，维护容量水位及实况状态视图。
 * 活跃槽位与分组排队查询提供默认空实现，便于按需扩展。
 */
public interface ShoebillReporter {
    /** 记录一次请求的完整指标事件。 */
    void recordRequest(RequestMetricEvent event);

    /** 记录一次服务级 QPS 拒绝。 */
    void recordServiceQpsRejected();

    /** 记录请求进入指定模型与分组的队列及触发条件。 */
    void recordQueueEnqueued(String modelCode, String groupName, String triggerCondition);

    /** 记录指定模型与供应商返回的上游 429。 */
    void recordUpstream429(String modelCode, String providerName);

    /** 刷新当前模型、分组与实例维度的容量水位。 */
    void refreshCapacityGauges(List<CapacityGaugeRow> rows);

    /** 获取当前分组与用户的实时运行状态快照。 */
    LiveStatusView getLiveStatus();

    /** 注册一个正在占用或排队中的活跃请求槽位。 */
    default void registerActiveSlot(ActiveSlotSnapshot slot) {
    }

    /** 按请求 ID 注销活跃请求槽位。 */
    default void unregisterActiveSlot(String requestId) {
    }

    /** 返回当前已注册的活跃请求槽位快照列表。 */
    default List<ActiveSlotSnapshot> listActiveSlots() {
        return List.of();
    }

    /** 按分组与模型维度汇总当前排队请求数。 */
    default Map<String, Long> queuedCountByGroupModel() {
        return Map.of();
    }
}
