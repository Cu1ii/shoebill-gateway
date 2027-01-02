package com.shoebill.reporter.dto;

/**
 * 用户实时状态行，展示指定用户在特定模型与分组下的当前活跃并发数与排队请求数。
 */
public record UserLiveRow(
        long userId,
        String modelCode,
        String groupName,
        long activeConcurrency,
        long queuedCount
) {
}
