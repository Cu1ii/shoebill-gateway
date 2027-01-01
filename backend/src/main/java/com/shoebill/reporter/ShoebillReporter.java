package com.shoebill.reporter;

import java.util.List;
import java.util.Map;

public interface ShoebillReporter {
    void recordRequest(RequestMetricEvent event);

    void recordServiceQpsRejected();

    void recordQueueEnqueued(String modelCode, String groupName, String triggerCondition);

    void recordUpstream429(String modelCode, String providerName);

    void refreshCapacityGauges(List<CapacityGaugeRow> rows);

    LiveStatusView getLiveStatus();

    default void registerActiveSlot(ActiveSlotSnapshot slot) {
    }

    default void unregisterActiveSlot(String requestId) {
    }

    default List<ActiveSlotSnapshot> listActiveSlots() {
        return List.of();
    }

    default Map<String, Long> queuedCountByGroupModel() {
        return Map.of();
    }
}
