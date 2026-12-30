package com.shoebill.reporter;

import java.util.List;

public interface ShoebillReporter {
    void recordRequest(RequestMetricEvent event);

    void recordServiceQpsRejected();

    void recordQueueEnqueued(String modelCode, String groupName, String triggerCondition);

    void recordUpstream429(String modelCode, String providerName);

    void refreshCapacityGauges(List<CapacityGaugeRow> rows);

    LiveStatusView getLiveStatus();
}
