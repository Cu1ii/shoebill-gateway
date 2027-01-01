package com.shoebill.consumption;

import java.math.BigDecimal;
import java.util.List;

public interface ConsumptionQueryApi {

    List<RecordSummaryRow> queryRecentRecordsForWindow(
            String startTime,
            String endTime,
            Long modelId,
            Long groupId,
            int limit
    );

    record RecordSummaryRow(
            String createTime,
            String disposition,
            String rejectReason,
            boolean success,
            long execDurationMs,
            long inputTokens,
            long cachedInputTokens,
            long outputTokens,
            BigDecimal costUsd
    ) {}
}
