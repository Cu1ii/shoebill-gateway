package com.shoebill.consumption.api;

import java.math.BigDecimal;
import java.util.List;

/**
 * 消费用量查询对外接口，提供指定时间窗口内的请求用量摘要，
 * 用于配额、风控等场景快速获取近期调用的处置结果、耗时、Token 与成本概况。
 */
public interface ConsumptionQueryApi {

    /**
     * 查询指定时间窗口内（可按模型、分组过滤）的近期用量记录摘要。
     * 实现侧会将 limit 约束在 1~20000 之间，空结果返回空列表。
     */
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
