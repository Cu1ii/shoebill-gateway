package com.shoebill.reporter.dto;

/**
 * 活跃请求槽位快照，描述请求对应的用户、分组、模型归属及当前是否处于排队状态。
 */
public record ActiveSlotSnapshot(
        String requestId,
        long userId,
        String username,
        long groupId,
        String groupName,
        long modelId,
        String modelCode,
        boolean queued
) {}
