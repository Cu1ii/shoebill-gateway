package com.shoebill.reporter.dto;

/**
 * 分组实时状态行，展示指定模型与分组下的并发容量使用情况及当前排队数量。
 */
public record GroupLiveRow(
        String modelCode,
        String groupName,
        long configuredConc,
        long availableConc,
        long activeConc,
        long queuedCount
) {
}
